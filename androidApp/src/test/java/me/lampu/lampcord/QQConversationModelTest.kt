package me.lampu.lampcord

import kotlinx.serialization.json.JsonPrimitive
import me.lampu.lampcord.shared.model.Activity
import me.lampu.lampcord.shared.model.Attachment
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.ClientStatus
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.model.PresenceUpdate
import me.lampu.lampcord.shared.model.Relationship
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.state.ChannelBadge
import me.lampu.lampcord.shared.state.GuildBadge
import me.lampu.lampcord.shared.state.hasLatestPageGap
import me.lampu.lampcord.shared.ui.qq.QQConversationItem
import me.lampu.lampcord.shared.ui.qq.QQFriendGroup
import me.lampu.lampcord.shared.ui.qq.QQPinnedPrefs
import me.lampu.lampcord.shared.ui.qq.buildQQConversationList
import me.lampu.lampcord.shared.ui.qq.computeQQUnreadJumpInfo
import me.lampu.lampcord.shared.ui.qq.formatMessagePreview
import me.lampu.lampcord.shared.ui.qq.formatQQListTimeUtc
import me.lampu.lampcord.shared.ui.qq.formatQQPresenceLabel
import me.lampu.lampcord.shared.ui.qq.isQQAnnouncementOrNonChatChannel
import me.lampu.lampcord.shared.ui.qq.qqChatBadgeSummary
import me.lampu.lampcord.shared.ui.qq.qqUnreadLabel
import me.lampu.lampcord.shared.ui.qq.snowflakeToEpochMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QQConversationModelTest {

    private fun snowflakeAt(offsetMillis: Long): String {
        return (offsetMillis shl 22).toString()
    }

    @Test
    fun mixesDmsAndCollapsedServersByRecencyWithPinnedFirst() {
        val alice = User(id = "u1", username = "alice", global_name = "Alice")
        val bob = User(id = "u2", username = "bob", global_name = "Bob")

        val dmOlder = Channel(
            id = "dm1",
            type = 1,
            recipients = listOf(alice),
            last_message_id = JsonPrimitive(snowflakeAt(100_000L))
        )
        val dmPinnedOldest = Channel(
            id = "dm2",
            type = 1,
            recipients = listOf(bob),
            last_message_id = JsonPrimitive(snowflakeAt(50_000L))
        )

        val guild = Guild(id = "g1", name = "游戏开黑群")
        val general = Channel(
            id = "c1",
            type = 0,
            guild_id = "g1",
            name = "综合讨论",
            last_message_id = JsonPrimitive(snowflakeAt(200_000L))
        )
        val news = Channel(
            id = "c2",
            type = 5,
            guild_id = "g1",
            name = "公告",
            last_message_id = JsonPrimitive(snowflakeAt(150_000L))
        )

        val list = buildQQConversationList(
            privateChannels = listOf(dmOlder, dmPinnedOldest),
            guilds = listOf(guild),
            allChannels = mapOf(general.id to general, news.id to news),
            channelBadges = mapOf(
                general.id to ChannelBadge(unread = true, mentions = 2),
                dmOlder.id to ChannelBadge(unread = true, mentions = 1)
            ),
            guildBadges = mapOf("g1" to GuildBadge(unread = true, mentions = 2)),
            recentIds = emptyMap(),
            mutedChannelIds = emptySet(),
            mutedGuildIds = emptySet(),
            localPinnedKeys = setOf(QQPinnedPrefs.dmKey("dm2")),
            users = mapOf(alice.id to alice, bob.id to bob),
            relationships = listOf(Relationship(id = "u2", type = 1, user = bob, nickname = "老王")),
            presences = mapOf("u1" to PresenceUpdate(user_id = "u1", status = "online")),
            currentUserId = "me"
        )

        assertEquals(4, list.size)
        // 1. Pinned DM always comes first and uses QQ friend remark nickname
        val first = list[0] as QQConversationItem.DirectMessage
        assertEquals("老王", first.title)
        assertTrue(first.isPinned)

        // 2. Community text chat channel is prioritized ahead of non-pinned DMs & ServerFolders
        val second = list[1] as QQConversationItem.ServerTextChannel
        assertEquals("游戏开黑群", second.title)
        assertEquals("综合讨论", second.channelDisplayName)
        assertEquals("[有人@我]", second.mentionPrefix)
        assertEquals(2, second.mentionCount)
        assertEquals("c1", second.channel.id)

        // 3. Non-pinned DM comes next
        val third = list[2] as QQConversationItem.DirectMessage
        assertEquals("Alice", third.title)
        assertTrue(third.isUnread)
        assertFalse(third.isPinned)

        // 4. ServerFolder remains available for the 社区目录 tab
        val fourth = list[3] as QQConversationItem.ServerFolder
        assertEquals("游戏开黑群", fourth.title)
        assertEquals("c1", fourth.latestChannel?.id)
        assertEquals(2, fourth.textChannelCount)
    }

    @Test
    fun pinnedPrefsToggleAddsAndRemovesKeyCleanly() {
        val raw0 = "[]"
        val key = QQPinnedPrefs.guildKey("12345")
        val raw1 = QQPinnedPrefs.togglePinnedKey(raw0, key)
        assertTrue(key in QQPinnedPrefs.parsePinnedKeys(raw1))

        val raw2 = QQPinnedPrefs.togglePinnedKey(raw1, key)
        assertFalse(key in QQPinnedPrefs.parsePinnedKeys(raw2))
    }

    @Test
    fun snowflakeTimestampDecodesDiscordEpochCorrectly() {
        val ts = snowflakeToEpochMillis(snowflakeAt(60_000L))
        assertEquals(1420070400000L + 60_000L, ts)
    }

    @Test
    fun groupDmAndMutedServerAggregateCorrectly() {
        val u1 = User(id = "u1", username = "tom", global_name = "Tom")
        val u2 = User(id = "u2", username = "jerry", global_name = "Jerry")
        val gdm = Channel(
            id = "gdm1",
            type = 3,
            recipients = listOf(u1, u2),
            last_message_id = JsonPrimitive(snowflakeAt(300_000L))
        )
        val mutedGuild = Guild(id = "g_muted", name = "静音社区")
        val ch = Channel(id = "ch1", type = 0, guild_id = "g_muted", name = "water", last_message_id = JsonPrimitive(snowflakeAt(100_000L)))

        val list = buildQQConversationList(
            privateChannels = listOf(gdm),
            guilds = listOf(mutedGuild),
            allChannels = mapOf(ch.id to ch),
            channelBadges = mapOf(ch.id to ChannelBadge(unread = true, mentions = 0)),
            guildBadges = mapOf("g_muted" to GuildBadge(unread = true, mentions = 0)),
            recentIds = emptyMap(),
            mutedChannelIds = emptySet(),
            mutedGuildIds = setOf("g_muted"),
            localPinnedKeys = emptySet(),
            users = mapOf(u1.id to u1, u2.id to u2),
            relationships = emptyList(),
            presences = emptyMap(),
            currentUserId = "me"
        )

        // Community text channel is prioritized first, then GroupDm, then ServerFolder
        val chItem = list[0] as QQConversationItem.ServerTextChannel
        assertEquals("静音社区", chItem.title)
        assertEquals("water", chItem.channelDisplayName)
        assertTrue(chItem.isMuted)

        val groupItem = list[1] as QQConversationItem.GroupDm
        assertEquals("Tom、Jerry", groupItem.title)
        assertEquals(3, groupItem.memberCount)
        assertNull(groupItem.mentionPrefix)

        val serverItem = list[2] as QQConversationItem.ServerFolder
        assertTrue(serverItem.isMuted)
        assertTrue(serverItem.isUnread)
        assertEquals(0, serverItem.mentionCount)
    }

    @Test
    fun formatsMessagePreviewsAndPresenceLabelsInQQStyle() {
        val author = User(id = "u1", username = "alice", global_name = "小红")
        val imgMsg = Message(
            id = "m1",
            channel_id = "c1",
            author = author,
            content = "",
            timestamp = "2026-12-25T01:00:00Z",
            attachments = listOf(
                Attachment(
                    id = "a1",
                    filename = "cat.png",
                    size = 123,
                    url = "https://x",
                    proxy_url = "https://x",
                    content_type = "image/png"
                )
            )
        )
        assertEquals("小红: [图片]", formatMessagePreview(imgMsg, showSenderName = true))
        assertEquals("[图片]", formatMessagePreview(imgMsg, showSenderName = false))

        val mobileLabel = formatQQPresenceLabel("mobile", PresenceUpdate(status = "online", client_status = ClientStatus(mobile = "online")))
        assertEquals("手机在线", mobileLabel)

        val gamingLabel = formatQQPresenceLabel(
            "online",
            PresenceUpdate(status = "online", activities = listOf(Activity(name = "Valorant", type = 0)))
        )
        assertEquals("正在玩 Valorant", gamingLabel)
    }

    @Test
    fun friendGroupsRoundTripAndTimeFormattingWork() {
        val groups = listOf(QQFriendGroup(id = "g1", name = "开黑好友", userIds = listOf("u1", "u2")))
        val encoded = QQPinnedPrefs.encodeFriendGroups(groups)
        assertEquals(groups, QQPinnedPrefs.parseFriendGroups(encoded))

        val now = 1766620800000L // 2025-12-25 00:00:00 UTC
        val today = now + 3_900_000L // 01:05
        assertEquals("01:05", formatQQListTimeUtc(today, nowMillis = now))
        val yesterday = now - 3_600_000L // 2025-12-24 23:00
        assertEquals("昨天", formatQQListTimeUtc(yesterday, nowMillis = now))
    }

    @Test
    fun excludesNonTextChannelsFromHomeDirectChatChannels() {
        val guild = Guild(id = "g_non_text", name = "语音与公告社区")
        val voice = Channel(id = "v1", type = 2, guild_id = "g_non_text", name = "语音房")
        val announce = Channel(id = "a1", type = 5, guild_id = "g_non_text", name = "官方公告")
        val forum = Channel(id = "f1", type = 15, guild_id = "g_non_text", name = "帖子区")

        val list = buildQQConversationList(
            privateChannels = emptyList(),
            guilds = listOf(guild),
            allChannels = mapOf(voice.id to voice, announce.id to announce, forum.id to forum),
            channelBadges = emptyMap(),
            guildBadges = emptyMap(),
            recentIds = emptyMap(),
            mutedChannelIds = emptySet(),
            mutedGuildIds = emptySet(),
            localPinnedKeys = emptySet(),
            users = emptyMap(),
            relationships = emptyList(),
            presences = emptyMap(),
            currentUserId = "me"
        )

        assertTrue(list.none { it is QQConversationItem.ServerTextChannel })
    }

    private fun testMsg(id: Long, pending: Boolean = false): Message = Message(
        id = id.toString(),
        channel_id = "c1",
        content = "msg $id",
        timestamp = "2026-12-25T10:00:00Z",
        isPending = pending
    )

    @Test
    fun detectsLatestPageGapAndIgnoresContiguousOrPendingMessages() {
        val cachedOld = listOf(testMsg(100), testMsg(90), testMsg(80))
        val contiguousLatest = listOf(testMsg(120), testMsg(110), testMsg(100))
        assertFalse(hasLatestPageGap(cachedOld, contiguousLatest))

        val gappedLatest = listOf(testMsg(250), testMsg(220), testMsg(200))
        assertTrue(hasLatestPageGap(cachedOld, gappedLatest))

        val withHighPending = listOf(testMsg(999, pending = true), testMsg(100), testMsg(90))
        assertTrue(hasLatestPageGap(withHighPending, gappedLatest))
    }

    @Test
    fun computesUnreadJumpInfoForExactEstimatedAndEmptyCases() {
        // Descending order (index 0 = newest)
        val msgs = listOf(
            testMsg(500, pending = true), // pending ignored
            testMsg(305),
            testMsg(304),
            testMsg(303),
            testMsg(300), // ack boundary
            testMsg(299)
        )

        val exact = computeQQUnreadJumpInfo(msgs, ackMessageId = "300", hasMoreHistory = true)!!
        assertEquals("303", exact.firstUnreadMessageId)
        assertEquals(3, exact.firstUnreadIndex)
        assertEquals(3, exact.unreadCountInCache)
        assertFalse(exact.isEstimatedPlus)
        assertEquals("3条新消息", exact.badgeText)

        // All loaded messages are strictly newer than ack -> estimated '+' when hasMoreHistory = true
        val allUnread = (50 downTo 1).map { testMsg(1000L + it) }
        val estimated = computeQQUnreadJumpInfo(allUnread, ackMessageId = "500", hasMoreHistory = true)!!
        assertEquals("1001", estimated.firstUnreadMessageId)
        assertEquals(49, estimated.firstUnreadIndex)
        assertEquals(50, estimated.unreadCountInCache)
        assertTrue(estimated.isEstimatedPlus)
        assertEquals("50+条新消息", estimated.badgeText)

        // Same list when channel has no older history -> exact count without '+'
        val exactNoMore = computeQQUnreadJumpInfo(allUnread, ackMessageId = "500", hasMoreHistory = false)!!
        assertFalse(exactNoMore.isEstimatedPlus)
        assertEquals("50条新消息", exactNoMore.badgeText)

        // All read or invalid ack -> null
        assertNull(computeQQUnreadJumpInfo(msgs, ackMessageId = "305", hasMoreHistory = true))
        assertNull(computeQQUnreadJumpInfo(msgs, ackMessageId = "0", hasMoreHistory = true))
        assertNull(computeQQUnreadJumpInfo(msgs, ackMessageId = null, hasMoreHistory = true))
    }

    @Test
    fun v160SurfacesRedDraftPrefixAndPreviewInConversationList() {
        val dmChannel = Channel(
            id = "dm_draft_1",
            type = 1,
            recipient_ids = listOf("u_peer"),
            last_message_id = kotlinx.serialization.json.JsonPrimitive("1200000000000000000")
        )
        val peer = User(id = "u_peer", username = "alice", global_name = "Alice")
        val items = buildQQConversationList(
            privateChannels = listOf(dmChannel),
            guilds = emptyList(),
            allChannels = emptyMap(),
            channelBadges = emptyMap(),
            guildBadges = emptyMap(),
            recentIds = emptyMap(),
            mutedChannelIds = emptySet(),
            mutedGuildIds = emptySet(),
            localPinnedKeys = emptySet(),
            users = mapOf("u_peer" to peer),
            relationships = emptyList(),
            presences = emptyMap(),
            currentUserId = "u_me",
            draftMessages = mapOf("dm_draft_1" to "等会一起吃晚饭吗\n我快到了")
        )
        assertEquals(1, items.size)
        val dm = items.first() as QQConversationItem.DirectMessage
        assertEquals("[草稿]", dm.mentionPrefix)
        assertEquals("等会一起吃晚饭吗 我快到了", dm.subtitle)
    }

    @Test
    fun v160ShowsActualUnreadChatCountAndExcludesAnnouncementChannels() {
        val guild = Guild(id = "g_chat", name = "测试社区")
        val chatCh = Channel(id = "c_chat", type = 0, name = "general-chat", guild_id = guild.id, position = 0)
        val announceCh = Channel(id = "c_ann", type = 5, name = "announcements", guild_id = guild.id, position = 1)
        val rulesCh = Channel(id = "c_rules", type = 0, name = "公告通知", guild_id = guild.id, position = 2)

        assertFalse(isQQAnnouncementOrNonChatChannel(chatCh))
        assertFalse(isQQAnnouncementOrNonChatChannel(chatCh.copy(name = "technology")))
        assertTrue(isQQAnnouncementOrNonChatChannel(chatCh.copy(name = "server-announcements")))
        assertTrue(isQQAnnouncementOrNonChatChannel(announceCh))
        assertTrue(isQQAnnouncementOrNonChatChannel(rulesCh))

        val items = buildQQConversationList(
            privateChannels = emptyList(),
            guilds = listOf(guild),
            allChannels = mapOf(chatCh.id to chatCh, announceCh.id to announceCh, rulesCh.id to rulesCh),
            channelBadges = mapOf(
                chatCh.id to ChannelBadge(unread = true, mentions = 2, unreadCount = 17),
                announceCh.id to ChannelBadge(unread = true, mentions = 9, unreadCount = 9),
                rulesCh.id to ChannelBadge(unread = true, mentions = 5, unreadCount = 5)
            ),
            guildBadges = mapOf(guild.id to GuildBadge(unread = true, mentions = 16)),
            recentIds = mapOf(chatCh.id to "100", announceCh.id to "200"),
            mutedChannelIds = emptySet(),
            mutedGuildIds = emptySet(),
            localPinnedKeys = emptySet(),
            users = emptyMap(),
            relationships = emptyList(),
            presences = emptyMap(),
            currentUserId = "u_me"
        )
        val chatRow = items.filterIsInstance<QQConversationItem.ServerTextChannel>().single()
        assertEquals(17, chatRow.unreadCount)
        val folderRow = items.filterIsInstance<QQConversationItem.ServerFolder>().single()
        assertEquals(chatCh.id, folderRow.latestChannel?.id)
        assertEquals(17, folderRow.unreadCount)
        assertEquals(2, folderRow.mentionCount)
    }

    @Test
    fun announcementOnlyGuildCannotFallBackToATextNoticeOrGuildMentions() {
        val guild = Guild(id = "g", name = "公告社区")
        val notice = Channel(id = "notice", type = 0, guild_id = guild.id, name = "公告通知")
        val news = Channel(id = "news", type = 5, guild_id = guild.id, name = "news")
        val rows = buildQQConversationList(
            privateChannels = emptyList(), guilds = listOf(guild),
            allChannels = listOf(notice, news).associateBy { it.id },
            channelBadges = listOf(notice, news).associate { it.id to ChannelBadge(unread = true, mentions = 5, unreadCount = 7) },
            guildBadges = mapOf(guild.id to GuildBadge(unread = true, mentions = 10)),
            recentIds = emptyMap(), mutedChannelIds = emptySet(), mutedGuildIds = emptySet(),
            localPinnedKeys = emptySet(), users = emptyMap(), relationships = emptyList(),
            presences = emptyMap(), currentUserId = "me"
        )
        val folder = rows.single() as QQConversationItem.ServerFolder
        assertFalse(folder.isUnread)
        assertEquals(0, folder.unreadCount)
        assertEquals(0, folder.mentionCount)
    }

    @Test
    fun bottomBadgeSumsOnlyEligibleChatsAndNeverInventsAnUnknownCount() {
        val dm = Channel(id = "dm", type = 1)
        val chat = Channel(id = "chat", type = 0, guild_id = "g", name = "general")
        val excluded = listOf(chat.copy(id = "ann", type = 5), chat.copy(id = "rules", name = "rules"),
            chat.copy(id = "muted"))
        val privateChats = listOf(dm, dm.copy(id = "spam", is_spam = true), dm.copy(id = "request", is_message_request = true))
        val badges = (privateChats + excluded + chat).associate { it.id to ChannelBadge(unread = true, mentions = 1, unreadCount = 17) }
        val total = qqChatBadgeSummary(privateChats, excluded + chat, badges) { it.id == "muted" }
        assertEquals(34, total.count)
        assertFalse(total.estimated)
        val unknown = qqChatBadgeSummary(listOf(dm), emptyList(), mapOf(dm.id to ChannelBadge(unread = true, mentions = 8))) { false }
        assertTrue(unknown.hasUnread)
        assertNull(qqUnreadLabel(unknown.count, unknown.estimated))
        assertEquals("17", qqUnreadLabel(17, false))
        assertEquals("50+", qqUnreadLabel(50, true))
        assertEquals("99+", qqUnreadLabel(100, false))
        assertFalse(qqChatBadgeSummary(emptyList(), excluded, badges) { it.id == "muted" }.hasUnread)
    }
}
