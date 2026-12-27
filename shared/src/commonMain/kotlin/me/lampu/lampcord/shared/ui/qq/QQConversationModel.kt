package me.lampu.lampcord.shared.ui.qq

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.model.PresenceUpdate
import me.lampu.lampcord.shared.model.Relationship
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.state.ChannelBadge
import me.lampu.lampcord.shared.state.GuildBadge
import me.lampu.lampcord.shared.utils.CleanUtils
import me.lampu.lampcord.shared.utils.PlatformLock
import me.lampu.lampcord.shared.utils.platformSynchronized
import kotlin.time.Clock
import kotlin.time.Instant

private const val DISCORD_EPOCH_MS = 1420070400000L

private val qqJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Lightweight persistent last-message preview cache (max 120 channels) stored outside Compose state
 * so cold-start Home shows real message snippets instead of generic placeholders.
 */
object QQPreviewCache {
    private const val PREF_KEY_PREFIX = "qq_last_preview_v2_"
    private const val MAX_ENTRIES = 120
    private val lock = PlatformLock()
    private val cache = linkedMapOf<String, String>()
    private var activeAccountId: String? = null
    private var loadedForAccount: String? = null

    fun setActiveAccount(accountId: String?) {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() }
        platformSynchronized(lock) {
            if (activeAccountId != clean) {
                activeAccountId = clean
                cache.clear()
                loadedForAccount = null
            }
        }
    }

    fun clearInMemory() {
        platformSynchronized(lock) {
            cache.clear()
            activeAccountId = null
            loadedForAccount = null
        }
    }

    private fun prefKeyFor(accountId: String): String = "$PREF_KEY_PREFIX$accountId"

    private fun ensureLoadedLocked() {
        val accountId = activeAccountId ?: return
        if (loadedForAccount == accountId) return
        loadedForAccount = accountId
        cache.clear()
        runCatching {
            val raw = me.lampu.lampcord.shared.settings.Settings.shared.getRawString(prefKeyFor(accountId), "{}")
            if (raw.isNotBlank() && raw != "{}") {
                val map = qqJson.decodeFromString<Map<String, String>>(raw)
                map.forEach { (k, v) -> if (v.isNotBlank()) cache[k] = v }
            }
        }
    }

    fun snapshot(accountId: String? = null): Map<String, String> = platformSynchronized(lock) {
        if (!accountId.isNullOrBlank() && activeAccountId != accountId) {
            activeAccountId = accountId
            cache.clear()
            loadedForAccount = null
        }
        ensureLoadedLocked()
        cache.toMap()
    }

    fun record(channelId: String, preview: String?, accountId: String? = null) {
        val clean = preview?.trim()?.take(90)?.takeIf { it.isNotEmpty() } ?: return
        val result = platformSynchronized(lock) {
            if (!accountId.isNullOrBlank() && activeAccountId != accountId) {
                activeAccountId = accountId
                cache.clear()
                loadedForAccount = null
            }
            val owner = activeAccountId ?: return@platformSynchronized null
            ensureLoadedLocked()
            if (cache[channelId] == clean) return@platformSynchronized null
            cache.remove(channelId)
            cache[channelId] = clean
            while (cache.size > MAX_ENTRIES) {
                val oldest = cache.keys.firstOrNull() ?: break
                cache.remove(oldest)
            }
            owner to cache.toMap()
        } ?: return
        runCatching {
            me.lampu.lampcord.shared.settings.Settings.shared.putRawString(
                prefKeyFor(result.first),
                qqJson.encodeToString(result.second)
            )
        }
    }
}

/**
 * Local QQ-style friend grouping stored in Settings.qqFriendGroupsJson.
 */
@Serializable
data class QQFriendGroup(
    val id: String,
    val name: String,
    val userIds: List<String> = emptyList(),
    val collapsed: Boolean = false
)

object QQPinnedPrefs {
    fun dmKey(channelId: String): String = "dm:$channelId"
    fun guildKey(guildId: String): String = "guild:$guildId"
    fun guildChannelKey(channelId: String): String = "gch:$channelId"

    fun parsePinnedKeys(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        return runCatching { qqJson.decodeFromString<List<String>>(raw).toSet() }
            .getOrDefault(emptySet())
    }

    fun togglePinnedKey(raw: String, key: String): String {
        val current = runCatching { qqJson.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
            .toMutableList()
        if (key in current) current.remove(key) else current.add(0, key)
        return qqJson.encodeToString(current)
    }

    fun setPinnedKey(raw: String, key: String, pinned: Boolean): String {
        val current = runCatching { qqJson.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
            .toMutableList()
        current.remove(key)
        if (pinned) current.add(0, key)
        return qqJson.encodeToString(current)
    }

    fun parseFriendGroups(raw: String): List<QQFriendGroup> {
        if (raw.isBlank()) return emptyList()
        return runCatching { qqJson.decodeFromString<List<QQFriendGroup>>(raw) }
            .getOrDefault(emptyList())
    }

    fun encodeFriendGroups(groups: List<QQFriendGroup>): String =
        qqJson.encodeToString(groups)
}

/**
 * Unified QQ Messages tab item:
 * - [DirectMessage]: 1v1 Discord DM
 * - [GroupDm]: Discord Group DM (mapped to QQ discussion group)
 * - [ServerFolder]: Collapsed Discord Server row (1 row per server -> opens channel folder)
 */
sealed class QQConversationItem {
    abstract val key: String
    abstract val title: String
    abstract val subtitle: String
    abstract val mentionPrefix: String?
    abstract val avatarUrl: String?
    abstract val lastActivityMillis: Long
    abstract val isPinned: Boolean
    abstract val isUnread: Boolean
    abstract val unreadCount: Int
    abstract val unreadEstimated: Boolean
    abstract val mentionCount: Int
    abstract val isMuted: Boolean

    data class DirectMessage(
        override val key: String,
        val channel: Channel,
        val peer: User?,
        override val title: String,
        override val subtitle: String,
        override val mentionPrefix: String?,
        override val avatarUrl: String?,
        val onlineStatus: String,
        override val lastActivityMillis: Long,
        override val isPinned: Boolean,
        override val isUnread: Boolean,
        override val unreadCount: Int,
        override val mentionCount: Int,
        override val isMuted: Boolean,
        override val unreadEstimated: Boolean = false,
    ) : QQConversationItem()

    data class GroupDm(
        override val key: String,
        val channel: Channel,
        val memberCount: Int,
        override val title: String,
        override val subtitle: String,
        override val mentionPrefix: String?,
        override val avatarUrl: String?,
        override val lastActivityMillis: Long,
        override val isPinned: Boolean,
        override val isUnread: Boolean,
        override val unreadCount: Int,
        override val mentionCount: Int,
        override val isMuted: Boolean,
        override val unreadEstimated: Boolean = false,
    ) : QQConversationItem()

    data class ServerTextChannel(
        override val key: String,
        val guild: Guild,
        val channel: Channel,
        val guildName: String,
        val channelDisplayName: String,
        override val title: String,
        override val subtitle: String,
        override val mentionPrefix: String?,
        override val avatarUrl: String?,
        override val lastActivityMillis: Long,
        override val isPinned: Boolean,
        override val isUnread: Boolean,
        override val unreadCount: Int,
        override val mentionCount: Int,
        override val isMuted: Boolean,
        override val unreadEstimated: Boolean = false,
    ) : QQConversationItem()

    data class ServerFolder(
        override val key: String,
        val guild: Guild,
        val latestChannel: Channel?,
        val textChannelCount: Int,
        val unreadChannelCount: Int,
        override val title: String,
        override val subtitle: String,
        override val mentionPrefix: String?,
        override val avatarUrl: String?,
        override val lastActivityMillis: Long,
        override val isPinned: Boolean,
        override val isUnread: Boolean,
        override val unreadCount: Int,
        override val mentionCount: Int,
        override val isMuted: Boolean,
        override val unreadEstimated: Boolean = false,
    ) : QQConversationItem()
}

fun snowflakeToEpochMillis(snowflake: String?): Long {
    val id = snowflake?.toLongOrNull() ?: return 0L
    if (id <= 0L) return 0L
    return (id ushr 22) + DISCORD_EPOCH_MS
}

fun formatMessagePreview(message: Message?, showSenderName: Boolean = false): String? {
    if (message == null) return null
    // Never cache/display ephemeral (flag bit 6 = 64) or unsent pending messages in Home previews
    if (message.isPending || ((message.flags ?: 0) and 64) != 0) return null
    val body = when {
        message.content.isNotBlank() -> message.content.replace('\n', ' ').trim()
        !message.attachments.isNullOrEmpty() -> {
            val first = message.attachments.first()
            val ct = first.content_type.orEmpty()
            when {
                ct.startsWith("image/") -> "[图片]"
                ct.startsWith("video/") -> "[视频]"
                ct.startsWith("audio/") -> "[语音]"
                else -> "[文件] ${first.filename}"
            }
        }
        !message.sticker_items.isNullOrEmpty() -> "[表情]"
        !message.embeds.isNullOrEmpty() -> "[链接卡片]"
        !message.message_snapshots.isNullOrEmpty() -> "[转发消息]"
        else -> "[新消息]"
    }
    return if (showSenderName) {
        val sender = message.author?.global_name ?: message.author?.username
        if (!sender.isNullOrBlank()) "$sender: $body" else body
    } else {
        body
    }
}

fun formatQQPresenceLabel(status: String?, presence: PresenceUpdate? = null): String {
    val custom = presence?.activities?.firstOrNull { it.type == 4 }?.state?.takeIf { it.isNotBlank() }
    if (custom != null) return custom
    val playing = presence?.activities?.firstOrNull { it.type == 0 }?.name?.takeIf { it.isNotBlank() }
    if (playing != null) return "正在玩 $playing"
    val listening = presence?.activities?.firstOrNull { it.type == 2 }?.details?.takeIf { it.isNotBlank() }
    if (listening != null) return "正在听 $listening"

    return when (status) {
        "mobile" -> "手机在线"
        "online" -> if (presence?.client_status?.desktop != null) "电脑在线" else "在线"
        "idle" -> "离开"
        "dnd" -> "忙碌"
        "streaming" -> "直播中"
        else -> "离线"
    }
}

fun formatQQListTimeUtc(epochMillis: Long, nowMillis: Long): String =
    formatQQListTime(epochMillis = epochMillis, nowMillis = nowMillis, timeZone = TimeZone.UTC)

fun formatQQListTime(
    epochMillis: Long,
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    if (epochMillis <= 0L) return ""
    return try {
        val msgDateTime = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(timeZone)
        val nowDate = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(timeZone).date
        val msgDate = msgDateTime.date
        val hh = msgDateTime.hour.toString().padStart(2, '0')
        val mm = msgDateTime.minute.toString().padStart(2, '0')
        when {
            msgDate == nowDate -> "$hh:$mm"
            msgDate == nowDate - DatePeriod(days = 1) -> "昨天"
            msgDate.year == nowDate.year -> "${msgDate.month.number}/${msgDate.day}"
            else -> "${msgDate.year}/${msgDate.month.number}/${msgDate.day}"
        }
    } catch (_: Exception) {
        ""
    }
}

fun formatQQChatTimeDivider(
    isoTimestamp: String,
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    return try {
        val instant = Instant.parse(isoTimestamp)
        val msgDateTime = instant.toLocalDateTime(timeZone)
        val nowDate = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(timeZone).date
        val msgDate = msgDateTime.date
        val hh = msgDateTime.hour.toString().padStart(2, '0')
        val mm = msgDateTime.minute.toString().padStart(2, '0')
        when {
            msgDate == nowDate -> "$hh:$mm"
            msgDate == nowDate - DatePeriod(days = 1) -> "昨天 $hh:$mm"
            msgDate.year == nowDate.year -> "${msgDate.month.number}月${msgDate.day}日 $hh:$mm"
            else -> "${msgDate.year}年${msgDate.month.number}月${msgDate.day}日 $hh:$mm"
        }
    } catch (_: Exception) {
        ""
    }
}

private val TEXT_LIKE_CHANNEL_TYPES = setOf(0, 5, 10, 11, 12, 15)
private val CHAT_CHANNEL_PRIORITY_KEYWORDS = listOf(
    "chat", "general", "lobby", "talk", "lounge", "main", "discussion",
    "chinese", "cn", "中文", "聊天", "闲聊", "灌水", "讨论", "综合", "大厅", "主频道", "水群", "交流"
)
// Match English words so e.g. "technology" is not mistaken for a log channel.
private val NON_CHAT_CHANNEL_NAME = Regex(
    "(^|[^a-z])(rules?|welcome|verify|announce(ments?)?|changelogs?|notices?|faq|info|bot-cmd|logs?)([^a-z]|$)" +
        "|规则|欢迎|验证|公告|通知|日志|说明"
)

fun isQQAnnouncementOrNonChatChannel(
    channel: Channel,
    channelNameFormatter: (String) -> String = { raw -> runCatching { CleanUtils.cleanChannelName(raw) }.getOrDefault(raw) }
): Boolean {
    val type = channel.type ?: 0
    if (type == 5) return true // Discord Announcement channel
    if (type != 0 && type != 1 && type != 3) return true
    if (channel.guild_id != null) {
        val lower = channelNameFormatter(channel.name ?: "").lowercase()
        if (NON_CHAT_CHANNEL_NAME.containsMatchIn(lower)) return true
    }
    return false
}

fun qqUnreadLabel(count: Int, estimated: Boolean): String? = when {
    count <= 0 -> null
    count > 99 -> "99+"
    estimated -> "$count+"
    else -> count.toString()
}

data class QQChatBadgeSummary(val count: Int, val estimated: Boolean, val hasUnread: Boolean)

fun qqChatBadgeSummary(
    privateChannels: List<Channel>,
    guildChannels: Collection<Channel>,
    badges: Map<String, ChannelBadge>,
    isMuted: (Channel) -> Boolean
): QQChatBadgeSummary {
    var count = 0
    var estimated = false
    var hasUnread = false
    fun include(ch: Channel) {
        val badge = badges[ch.id] ?: return
        if (!badge.unread && badge.unreadCount <= 0) return
        if (isMuted(ch) || isQQAnnouncementOrNonChatChannel(ch)) return
        hasUnread = true
        count += badge.unreadCount
        if (badge.estimated || badge.unreadCount == 0) estimated = true
    }
    privateChannels.forEach { ch ->
        if (ch.is_message_request != true && ch.is_spam != true) include(ch)
    }
    guildChannels.forEach { ch -> if (ch.guild_id != null) include(ch) }
    return QQChatBadgeSummary(count, estimated, hasUnread)
}

private fun chatChannelPriorityScore(cleanName: String, type: Int?): Int {
    val lower = cleanName.lowercase()
    var score = if ((type ?: 0) == 0) 100 else 10
    if (CHAT_CHANNEL_PRIORITY_KEYWORDS.any { lower.contains(it) }) score += 200
    return score
}

private fun selectPrimaryGuildChatChannels(
    guildChannels: List<Channel>,
    recentIds: Map<String, String>,
    channelBadges: Map<String, ChannelBadge>,
    mutedChannelIds: Set<String>,
    channelNameFormatter: (String) -> String,
): List<Channel> {
    if (guildChannels.isEmpty()) return emptyList()
    // Strictly pure text chat channels (type == 0); never surface voice/stage/forum/announcement channels on Home
    val candidates = guildChannels.filter { ch ->
        ch.type == 0 && !isQQAnnouncementOrNonChatChannel(ch, channelNameFormatter)
    }

    fun activityOf(ch: Channel): Long = listOfNotNull(recentIds[ch.id], ch.lastMessageId())
        .mapNotNull { it.toLongOrNull() }
        .maxOrNull() ?: 0L

    val ranked = candidates.sortedWith(
        compareByDescending<Channel> { ch ->
            val clean = channelNameFormatter(ch.name ?: "")
            chatChannelPriorityScore(clean, ch.type)
        }.thenByDescending { ch ->
            val cb = channelBadges[ch.id]
            val muted = ch.id in mutedChannelIds
            if (!muted && cb != null && (cb.mentions > 0 || cb.unread)) 1 else 0
        }.thenByDescending { ch ->
            activityOf(ch)
        }.thenBy { it.position ?: Int.MAX_VALUE }
    )

    val selected = mutableListOf<Channel>()
    val first = ranked.firstOrNull() ?: return emptyList()
    selected.add(first)

    // Optionally include a 2nd chat channel if it is also explicitly a chat-named channel with recent activity or unread
    val second = ranked.drop(1).firstOrNull { ch ->
        val clean = channelNameFormatter(ch.name ?: "").lowercase()
        val isExplicitChat = CHAT_CHANNEL_PRIORITY_KEYWORDS.any { clean.contains(it) }
        val cb = channelBadges[ch.id]
        val hasUnread = cb != null && (cb.unread || cb.mentions > 0) && ch.id !in mutedChannelIds
        isExplicitChat && (hasUnread || activityOf(ch) > 0L)
    }
    if (second != null) {
        selected.add(second)
    }

    // Also surface any other pure text channel with direct @mentions so no @me badge becomes a ghost unread
    ranked.forEach { ch ->
        if (ch !in selected) {
            val cb = channelBadges[ch.id]
            if (cb != null && cb.mentions > 0 && ch.id !in mutedChannelIds) {
                selected.add(ch)
            }
        }
    }
    return selected
}

/**
 * Pure aggregation function that builds the unified QQ Messages tab list
 * using the Server-Folder mode (each guild occupies one row; tapping opens its channel list).
 */
fun buildQQConversationList(
    privateChannels: List<Channel>,
    guilds: List<Guild>,
    allChannels: Map<String, Channel>,
    channelBadges: Map<String, ChannelBadge>,
    @Suppress("UNUSED_PARAMETER") guildBadges: Map<String, GuildBadge>,
    recentIds: Map<String, String>,
    mutedChannelIds: Set<String>,
    mutedGuildIds: Set<String>,
    localPinnedKeys: Set<String>,
    users: Map<String, User>,
    relationships: List<Relationship>,
    presences: Map<String, PresenceUpdate>,
    currentUserId: String?,
    latestCachedMessage: (String) -> Message? = { null },
    persistedPreviews: Map<String, String> = emptyMap(),
    draftMessages: Map<String, String> = emptyMap(),
    channelViewableFilter: (Guild, Channel) -> Boolean = { _, _ -> true },
    statusResolver: (String) -> String = { userId -> presences[userId]?.status ?: "offline" },
    channelNameFormatter: (String) -> String = { raw -> runCatching { CleanUtils.cleanChannelName(raw) }.getOrDefault(raw) },
): List<QQConversationItem> {
    val nicknameByUserId = relationships.mapNotNull { rel ->
        val uid = rel.user?.id ?: rel.user_id ?: rel.id
        val nick = rel.nickname?.takeIf { it.isNotBlank() }
        if (uid != null && nick != null) uid to nick else null
    }.toMap()

    val items = mutableListOf<QQConversationItem>()

    // 1. Private DMs & Group DMs
    for (channel in privateChannels) {
        if (channel.is_message_request == true || channel.is_spam == true) continue
        val key = QQPinnedPrefs.dmKey(channel.id)
        val badge = channelBadges[channel.id]
        val isMuted = channel.id in mutedChannelIds
        val isPinned = channel.isPinned() || key in localPinnedKeys
        val latestSnowflake = listOfNotNull(
            recentIds[channel.id],
            channel.lastMessageId(),
            channel.id
        ).maxByOrNull { it.toLongOrNull() ?: 0L }
        val activityMs = snowflakeToEpochMillis(latestSnowflake)
        val cachedLatest = latestCachedMessage(channel.id)
        val mentionCount = badge?.mentions ?: 0
        val chatUnreadCount = badge?.unreadCount ?: 0
        val isUnread = badge?.unread == true || chatUnreadCount > 0 || mentionCount > 0

        if (channel.type == 3) {
            val recipients = resolveDmRecipients(channel, users, currentUserId)
            val title = channel.name?.takeIf { it.isNotBlank() }
                ?: recipients.mapNotNull { nicknameByUserId[it.id] ?: it.global_name ?: it.username }
                    .joinToString("、")
                    .ifBlank { "群聊" }
            val draftText = draftMessages[channel.id]?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            val subtitle = draftText
                ?: formatMessagePreview(cachedLatest, showSenderName = true)
                ?: persistedPreviews[channel.id]
                ?: if (isUnread) "有新消息" else "${recipients.size + 1} 位成员"
            val avatarUrl = channel.icon?.let { CdnUrls.getChannelIconUrl(channel.id, it, 128) }
            items.add(
                QQConversationItem.GroupDm(
                    key = key,
                    channel = channel,
                    memberCount = recipients.size + 1,
                    title = title,
                    subtitle = subtitle,
                    mentionPrefix = when {
                        draftText != null -> "[草稿]"
                        mentionCount > 0 -> "[有人@我]"
                        else -> null
                    },
                    avatarUrl = avatarUrl,
                    lastActivityMillis = activityMs,
                    isPinned = isPinned,
                    isUnread = isUnread,
                    unreadCount = chatUnreadCount,
                    unreadEstimated = badge?.estimated == true,
                    mentionCount = mentionCount,
                    isMuted = isMuted
                )
            )
        } else {
            val recipients = resolveDmRecipients(channel, users, currentUserId)
            val peer = recipients.firstOrNull()
            val title = peer?.let { nicknameByUserId[it.id] ?: it.global_name ?: it.username } ?: "私聊"
            val status = peer?.let { statusResolver(it.id) } ?: "offline"
            val presence = peer?.let { presences[it.id] }
            val draftText = draftMessages[channel.id]?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            val subtitle = draftText
                ?: formatMessagePreview(cachedLatest, showSenderName = false)
                ?: persistedPreviews[channel.id]
                ?: if (isUnread) "发来一条新消息" else "[${formatQQPresenceLabel(status, presence)}]"
            val avatarUrl = peer?.let { CdnUrls.getUserAvatarUrl(it.id, it.avatar, 128) }
            items.add(
                QQConversationItem.DirectMessage(
                    key = key,
                    channel = channel,
                    peer = peer,
                    title = title,
                    subtitle = subtitle,
                    mentionPrefix = if (draftText != null) "[草稿]" else null,
                    avatarUrl = avatarUrl,
                    onlineStatus = status,
                    lastActivityMillis = activityMs,
                    isPinned = isPinned,
                    isUnread = isUnread,
                    unreadCount = chatUnreadCount,
                    unreadEstimated = badge?.estimated == true,
                    mentionCount = mentionCount,
                    isMuted = isMuted
                )
            )
        }
    }

    // 2. Collapsed Discord Servers (1 row per server)
    val channelsByGuild = allChannels.values
        .filter { it.guild_id != null && (it.type ?: 0) in TEXT_LIKE_CHANNEL_TYPES }
        .groupBy { it.guild_id!! }

    for (guild in guilds) {
        val key = QQPinnedPrefs.guildKey(guild.id)
        val guildChannels = channelsByGuild[guild.id].orEmpty().filter { ch -> channelViewableFilter(guild, ch) }
        val isMuted = guild.id in mutedGuildIds
        val isPinned = key in localPinnedKeys

        var latestChannel: Channel? = null
        var latestSnowflakeNum = 0L
        var unreadChannels = 0
        var chatUnreadMessageSum = 0
        var chatMentionSum = 0
        var anyChatChannelUnread = false
        var chatUnreadEstimated = false

        for (ch in guildChannels) {
            if (isQQAnnouncementOrNonChatChannel(ch, channelNameFormatter)) continue
            val sn = listOfNotNull(recentIds[ch.id], ch.lastMessageId())
                .mapNotNull { it.toLongOrNull() }
                .maxOrNull() ?: 0L
            if (sn > latestSnowflakeNum) {
                latestSnowflakeNum = sn
                latestChannel = ch
            }
            val cb = channelBadges[ch.id]
            val chMuted = ch.id in mutedChannelIds
            if (cb != null && (cb.unread || cb.unreadCount > 0 || cb.mentions > 0)) {
                anyChatChannelUnread = true
                if (!chMuted) {
                    unreadChannels++
                    chatUnreadMessageSum += cb.unreadCount
                    if (cb.estimated || cb.unreadCount == 0) chatUnreadEstimated = true
                    chatMentionSum += cb.mentions
                }
            }
        }
        val effectiveMentions = chatMentionSum
        val isUnread = anyChatChannelUnread
        val activityMs = if (latestSnowflakeNum > 0L) {
            snowflakeToEpochMillis(latestSnowflakeNum.toString())
        } else {
            snowflakeToEpochMillis(guild.id)
        }

        val latestCached = latestChannel?.let { latestCachedMessage(it.id) }
        val latestName = latestChannel?.name?.let { channelNameFormatter(it) }
        val preview = formatMessagePreview(latestCached, showSenderName = true)
        val subtitle = when {
            latestName != null && preview != null -> "#$latestName: $preview"
            latestName != null && unreadChannels > 1 -> "#$latestName 等 $unreadChannels 个频道有新消息"
            latestName != null && isUnread -> "#$latestName 有新消息"
            latestName != null -> "最近活跃 #$latestName · 共 ${guildChannels.size} 个频道"
            else -> "点击查看服务器频道"
        }

        val avatarUrl = CdnUrls.getGuildIconUrl(guild.id, guild.icon, 128)
        val guildTitle = guild.name ?: "服务器"

        // 2a. Direct primary text chat channels for this community (prioritized on Home feed)
        val primaryChatChannels = selectPrimaryGuildChatChannels(
            guildChannels = guildChannels,
            recentIds = recentIds,
            channelBadges = channelBadges,
            mutedChannelIds = mutedChannelIds,
            channelNameFormatter = channelNameFormatter
        )
        for (ch in primaryChatChannels) {
            val chKey = QQPinnedPrefs.guildChannelKey(ch.id)
            val chPinned = chKey in localPinnedKeys
            val chMuted = isMuted || ch.id in mutedChannelIds
            val cb = channelBadges[ch.id]
            val chMentions = cb?.mentions ?: 0
            val chUnreadCount = cb?.unreadCount ?: 0
            val chUnread = cb?.unread == true || chUnreadCount > 0 || chMentions > 0
            val chSnowflake = listOfNotNull(recentIds[ch.id], ch.lastMessageId(), ch.id)
                .maxByOrNull { it.toLongOrNull() ?: 0L }
            val chActivityMs = snowflakeToEpochMillis(chSnowflake)
            val chCleanName = channelNameFormatter(ch.name ?: "chat").ifBlank { "chat" }
            val chDraft = draftMessages[ch.id]?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            val chLatestMsg = latestCachedMessage(ch.id)
            val chPreview = formatMessagePreview(chLatestMsg, showSenderName = true) ?: persistedPreviews[ch.id]
            val chSubtitle = when {
                chDraft != null -> chDraft
                chPreview != null -> chPreview
                chUnread -> "有新消息 · 点击直接聊天"
                else -> "#$chCleanName · 文字聊天频道"
            }
            items.add(
                QQConversationItem.ServerTextChannel(
                    key = chKey,
                    guild = guild,
                    channel = ch,
                    guildName = guildTitle,
                    channelDisplayName = chCleanName,
                    title = guildTitle,
                    subtitle = chSubtitle,
                    mentionPrefix = when {
                        chDraft != null -> "[草稿]"
                        chMentions > 0 -> "[有人@我]"
                        else -> null
                    },
                    avatarUrl = avatarUrl,
                    lastActivityMillis = chActivityMs,
                    isPinned = chPinned,
                    isUnread = chUnread,
                    unreadCount = chUnreadCount,
                    unreadEstimated = cb?.estimated == true,
                    mentionCount = chMentions,
                    isMuted = chMuted
                )
            )
        }

        // 2b. Collapsed Server Folder (available in 社区目录 tab, or fallback if guild has 0 text channels)
        items.add(
            QQConversationItem.ServerFolder(
                key = key,
                guild = guild,
                latestChannel = latestChannel,
                textChannelCount = guildChannels.size,
                unreadChannelCount = unreadChannels,
                title = guildTitle,
                subtitle = subtitle,
                mentionPrefix = if (effectiveMentions > 0) "[有人@我]" else null,
                avatarUrl = avatarUrl,
                lastActivityMillis = activityMs,
                isPinned = isPinned,
                isUnread = isUnread,
                unreadCount = chatUnreadMessageSum,
                unreadEstimated = chatUnreadEstimated,
                mentionCount = effectiveMentions,
                isMuted = isMuted
            )
        )
    }

    return items.sortedWith(
        compareByDescending<QQConversationItem> { it.isPinned }
            .thenBy { item ->
                // Prioritize community text chat channels at top of Home feed, then DMs/GroupDMs, then ServerFolders
                when (item) {
                    is QQConversationItem.ServerTextChannel -> 0
                    is QQConversationItem.DirectMessage, is QQConversationItem.GroupDm -> 1
                    is QQConversationItem.ServerFolder -> 2
                }
            }
            .thenByDescending { it.lastActivityMillis }
            .thenBy { it.title.lowercase() }
    )
}

private fun resolveDmRecipients(
    channel: Channel,
    users: Map<String, User>,
    currentUserId: String?
): List<User> {
    val fallback = channel.recipients?.associateBy { it.id }.orEmpty()
    val ids = channel.recipients?.map { it.id }.orEmpty().ifEmpty { channel.recipient_ids.orEmpty() }
    val resolved = ids.mapNotNull { id -> users[id] ?: fallback[id] }
    val others = if (currentUserId != null) resolved.filter { it.id != currentUserId } else resolved
    return others.ifEmpty { resolved }
}
