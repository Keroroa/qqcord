package me.lampu.lampcord.shared.ui.qq

import androidx.compose.runtime.mutableStateListOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.utils.PlatformLock
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis
import me.lampu.lampcord.shared.utils.platformSynchronized

private val workspaceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Per-account persistent message draft store so drafts survive channel switches,
 * account switches, and cold restarts, and surface red `[草稿]` indicators on Home.
 */
object QQDraftPersistence {
    private const val KEY_PREFIX = "qq_drafts_v1_"
    private const val MAX_DRAFTS = 80
    private const val MAX_DRAFT_CHARS = 1000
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
            ensureLoadedLocked()
        }
    }

    fun clearInMemory() {
        platformSynchronized(lock) {
            cache.clear()
            activeAccountId = null
            loadedForAccount = null
        }
    }

    fun clearForAccount(accountId: String?) {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        platformSynchronized(lock) {
            if (activeAccountId == clean) {
                cache.clear()
            }
        }
        runCatching { Settings.shared.putRawString("$KEY_PREFIX$clean", "{}") }
    }

    fun loadInto(target: MutableMap<String, String>) {
        val snap = platformSynchronized(lock) {
            ensureLoadedLocked()
            cache.toMap()
        }
        target.clear()
        target.putAll(snap)
    }

    /** Side-effect-free read of drafts for the active account. */
    fun snapshot(): Map<String, String> = platformSynchronized(lock) {
        ensureLoadedLocked()
        cache.toMap()
    }

    /**
     * Records or deletes a draft only when [accountId] matches the currently active account
     * (prevents stale UI frames during account-switch exit transitions from mutating another account's drafts).
     */
    fun record(channelId: String, text: String?, accountId: String?) {
        val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (channelId.isBlank()) return
        val clean = text?.take(MAX_DRAFT_CHARS)?.takeIf { it.isNotBlank() }
        val toPersist = platformSynchronized(lock) {
            val owner = activeAccountId ?: return@platformSynchronized null
            if (owner != cleanAccountId) return@platformSynchronized null
            ensureLoadedLocked()
            val prev = cache[channelId]
            if (prev == clean) return@platformSynchronized null
            cache.remove(channelId)
            if (clean != null) {
                cache[channelId] = clean
                while (cache.size > MAX_DRAFTS) {
                    val oldest = cache.keys.firstOrNull() ?: break
                    cache.remove(oldest)
                }
            }
            owner to cache.toMap()
        } ?: return
        runCatching {
            Settings.shared.putRawString(
                "$KEY_PREFIX${toPersist.first}",
                workspaceJson.encodeToString(toPersist.second)
            )
        }
    }

    private fun ensureLoadedLocked() {
        val accountId = activeAccountId ?: return
        if (loadedForAccount == accountId) return
        loadedForAccount = accountId
        cache.clear()
        runCatching {
            val raw = Settings.shared.getRawString("$KEY_PREFIX$accountId", "{}")
            if (raw.isNotBlank() && raw != "{}") {
                val decoded = workspaceJson.decodeFromString<Map<String, String>>(raw)
                decoded.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) {
                        cache[k] = v.take(MAX_DRAFT_CHARS)
                    }
                }
            }
        }
    }
}

@Serializable
data class AccountSessionSnapshot(
    val unreadCount: Int = 0,
    val lastChannelId: String? = null,
    val lastGuildId: String? = null,
    val lastChannelLabel: String? = null,
    val updatedAtMs: Long = 0L
)

/**
 * Lightweight per-account session snapshot shown in QQAccountSwitcherSheet
 * (unread count + last visited chat channel) and used to restore session context across account switches.
 */
object QQAccountSnapshotStore {
    private const val KEY_PREFIX = "qq_acc_snapshot_v1_"
    private val lock = PlatformLock()
    private val cache = mutableMapOf<String, AccountSessionSnapshot>()
    // Survives MainScreen's Connected(sessionEpoch) recomposition so account-switch restore fires reliably once
    private var lastObservedSessionUserId: String? = null

    /**
     * Returns true ONLY when the user switched from a previous logged-in account to a different account
     * (never hijacks cold start when [lastObservedSessionUserId] was null).
     */
    fun consumeShouldRestoreOnSwitch(accountId: String?): Boolean {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return platformSynchronized(lock) {
            val prev = lastObservedSessionUserId
            lastObservedSessionUserId = clean
            prev != null && prev != clean
        }
    }

    fun record(
        accountId: String?,
        unreadCount: Int,
        lastChannelId: String? = null,
        lastGuildId: String? = null,
        lastChannelLabel: String? = null,
        clearLastChannel: Boolean = false
    ) {
        val cleanId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val next = platformSynchronized(lock) {
            val prev = getLocked(cleanId)
            val resolvedChId = if (clearLastChannel) null else (lastChannelId ?: prev?.lastChannelId)
            val resolvedGuildId = if (clearLastChannel) null else if (lastChannelId != null) lastGuildId else prev?.lastGuildId
            val resolvedLabel = if (clearLastChannel) null else (lastChannelLabel ?: prev?.lastChannelLabel)
            val candidate = AccountSessionSnapshot(
                unreadCount = unreadCount.coerceAtLeast(0),
                lastChannelId = resolvedChId,
                lastGuildId = resolvedGuildId,
                lastChannelLabel = resolvedLabel?.take(40),
                updatedAtMs = getCurrentTimeMillis()
            )
            if (prev != null &&
                prev.unreadCount == candidate.unreadCount &&
                prev.lastChannelId == candidate.lastChannelId &&
                prev.lastGuildId == candidate.lastGuildId &&
                prev.lastChannelLabel == candidate.lastChannelLabel
            ) {
                return@platformSynchronized null
            }
            cache[cleanId] = candidate
            candidate
        } ?: return
        runCatching {
            Settings.shared.putRawString("$KEY_PREFIX$cleanId", workspaceJson.encodeToString(next))
        }
    }

    fun get(accountId: String?): AccountSessionSnapshot? {
        val cleanId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return platformSynchronized(lock) { getLocked(cleanId) }
    }

    fun clearForAccount(accountId: String?) {
        val cleanId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        platformSynchronized(lock) {
            cache.remove(cleanId)
            if (lastObservedSessionUserId == cleanId) {
                lastObservedSessionUserId = null
            }
        }
        runCatching { Settings.shared.putRawString("$KEY_PREFIX$cleanId", "") }
    }

    private fun getLocked(accountId: String): AccountSessionSnapshot? {
        cache[accountId]?.let { return it }
        val raw = runCatching { Settings.shared.getRawString("$KEY_PREFIX$accountId", "") }.getOrDefault("")
        if (raw.isBlank()) return null
        val decoded = runCatching { workspaceJson.decodeFromString<AccountSessionSnapshot>(raw) }.getOrNull()
        if (decoded != null) cache[accountId] = decoded
        return decoded
    }
}

@Serializable
data class ReplyLaterItem(
    val messageId: String,
    val channelId: String,
    val guildId: String? = null,
    val authorName: String,
    val authorAvatarUrl: String? = null,
    val channelLabel: String,
    val preview: String,
    val savedAtMs: Long = 0L
)

/**
 * Per-account "稍后回复" (Reply Later) to-do list surfaced in QQDynamicTab.
 */
object QQReplyLaterStore {
    private const val KEY_PREFIX = "qq_reply_later_v1_"
    private const val MAX_ITEMS = 50
    private val lock = PlatformLock()
    private var activeAccountId: String? = null
    private var loadedForAccount: String? = null

    val items = mutableStateListOf<ReplyLaterItem>()

    fun setActiveAccount(accountId: String?) {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() }
        platformSynchronized(lock) {
            if (activeAccountId == clean && loadedForAccount == clean) return@platformSynchronized
            activeAccountId = clean
            loadedForAccount = clean
            val loaded = if (clean == null) {
                emptyList()
            } else {
                val raw = runCatching { Settings.shared.getRawString("$KEY_PREFIX$clean", "[]") }.getOrDefault("[]")
                if (raw.isBlank() || raw == "[]") emptyList()
                else runCatching { workspaceJson.decodeFromString<List<ReplyLaterItem>>(raw) }.getOrDefault(emptyList())
            }
            items.clear()
            items.addAll(loaded.take(MAX_ITEMS))
        }
    }

    fun clearInMemory() {
        platformSynchronized(lock) {
            activeAccountId = null
            loadedForAccount = null
            items.clear()
        }
    }

    fun clearForAccount(accountId: String?) {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        platformSynchronized(lock) {
            if (activeAccountId == clean) {
                items.clear()
            }
        }
        runCatching { Settings.shared.putRawString("$KEY_PREFIX$clean", "[]") }
    }

    fun isQueued(messageId: String): Boolean = items.any { it.messageId == messageId }

    fun toggle(item: ReplyLaterItem, accountId: String?): Boolean {
        val cleanId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val persisted = platformSynchronized(lock) {
            val owner = activeAccountId ?: return@platformSynchronized null
            if (owner != cleanId) return@platformSynchronized null
            val existsIdx = items.indexOfFirst { it.messageId == item.messageId }
            val added = if (existsIdx >= 0) {
                items.removeAt(existsIdx)
                false
            } else {
                items.add(0, item.copy(preview = item.preview.take(140), savedAtMs = getCurrentTimeMillis()))
                while (items.size > MAX_ITEMS) {
                    items.removeAt(items.lastIndex)
                }
                true
            }
            Triple(owner, added, items.toList())
        } ?: return false
        persistSnapshot(persisted.first, persisted.third)
        return persisted.second
    }

    fun remove(messageId: String, accountId: String?) {
        val cleanId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val persisted = platformSynchronized(lock) {
            val owner = activeAccountId ?: return@platformSynchronized null
            if (owner != cleanId) return@platformSynchronized null
            val idx = items.indexOfFirst { it.messageId == messageId }
            if (idx < 0) return@platformSynchronized null
            items.removeAt(idx)
            owner to items.toList()
        } ?: return
        persistSnapshot(persisted.first, persisted.second)
    }

    private fun persistSnapshot(owner: String, snapshot: List<ReplyLaterItem>) {
        runCatching {
            Settings.shared.putRawString("$KEY_PREFIX$owner", workspaceJson.encodeToString(snapshot))
        }
    }
}
