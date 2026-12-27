package me.lampu.lampcord.shared.state

import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.utils.PlatformLock
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis
import me.lampu.lampcord.shared.utils.platformSynchronized

@Serializable
enum class AccountStatus {
    VALID,
    REAUTH_REQUIRED
}

@Serializable
data class SavedAccount(
    val token: String,
    val user: User,
    val lastUsedAt: Long = 0L,
    val addedAt: Long = 0L,
    val status: AccountStatus = AccountStatus.VALID
) {
    val isExpired: Boolean
        get() = status == AccountStatus.REAUTH_REQUIRED

    override fun toString(): String =
        "SavedAccount(userId=${user.id}, username=${user.username}, status=$status, lastUsedAt=$lastUsedAt, token=***)"
}

/**
 * Multi-account local credential & metadata store.
 * - Deduplicates by `user.id` (primary key) and ensures a token cannot bind two different users.
 * - Tolerates single corrupt legacy entries without losing the rest of the list.
 * - Supports MRU ordering, explicit REAUTH_REQUIRED status (no silent vanishing on 401),
 *   and thread-safe immutable snapshots via [accountsFlow].
 */
class TokenStore(
    private val json: Json,
    private val readPersistedJson: () -> String = { Settings.shared.savedAccountsJson },
    private val writePersistedJson: (String) -> Unit = { Settings.shared.savedAccountsJson = it },
    private val clockMs: () -> Long = { getCurrentTimeMillis() }
) {
    private val lock = PlatformLock()
    private val accounts = mutableStateListOf<SavedAccount>()
    private val _accountsFlow = MutableStateFlow<List<SavedAccount>>(emptyList())
    val accountsFlow: StateFlow<List<SavedAccount>> = _accountsFlow.asStateFlow()

    init {
        load()
    }

    private fun load() {
        val raw = runCatching { readPersistedJson() }.getOrDefault("[]")
        if (raw.isBlank() || raw == "[]") return

        val parsed = mutableListOf<SavedAccount>()
        runCatching {
            val element = json.parseToJsonElement(raw)
            if (element is JsonArray) {
                element.forEach { item ->
                    val decoded = runCatching { json.decodeFromJsonElement<SavedAccount>(item) }.getOrNull()
                    if (decoded != null && decoded.user.id.isNotBlank()) {
                        val cleanToken = decoded.token.trim()
                        if (cleanToken.isNotEmpty() || decoded.status == AccountStatus.REAUTH_REQUIRED) {
                            parsed.add(decoded.copy(token = cleanToken))
                        }
                    }
                }
            }
        }

        val normalized = normalizeAccounts(parsed)
        platformSynchronized(lock) {
            accounts.clear()
            accounts.addAll(normalized)
            _accountsFlow.value = normalized
        }
    }

    private fun normalizeAccounts(input: List<SavedAccount>): List<SavedAccount> {
        val byUserId = LinkedHashMap<String, SavedAccount>()
        for (entry in input) {
            val existing = byUserId[entry.user.id]
            if (existing == null || entry.lastUsedAt >= existing.lastUsedAt) {
                byUserId[entry.user.id] = entry
            }
        }
        // Prevent the same non-empty token from binding to multiple distinct users
        val seenTokens = HashSet<String>()
        val result = mutableListOf<SavedAccount>()
        // Prefer the most recently used entry when resolving token collisions
        val ordered = byUserId.values.sortedByDescending { it.lastUsedAt }
        for (entry in ordered) {
            if (entry.token.isNotEmpty()) {
                if (!seenTokens.add(entry.token)) continue
            }
            result.add(entry)
        }
        return result
    }

    private fun saveLocked() {
        val snapshot = accounts.toList()
        _accountsFlow.value = snapshot
        runCatching {
            writePersistedJson(json.encodeToString(snapshot))
        }
    }

    fun getAccounts(): List<SavedAccount> = snapshot()

    fun snapshot(): List<SavedAccount> = platformSynchronized(lock) { accounts.toList() }

    /**
     * Returns accounts sorted for QQ-style switching:
     * 1. Active account pinned first (matching [activeUserId] or [activeToken])
     * 2. Remaining valid accounts ordered by `lastUsedAt` DESC, then `addedAt` DESC
     * 3. Expired (`REAUTH_REQUIRED`) accounts at the bottom ordered by `lastUsedAt` DESC
     */
    fun orderedAccounts(activeUserId: String? = null, activeToken: String? = null): List<SavedAccount> {
        val cleanActiveToken = activeToken?.trim().orEmpty()
        val list = snapshot()
        return list.sortedWith(
            compareByDescending<SavedAccount> { acc ->
                (!activeUserId.isNullOrBlank() && acc.user.id == activeUserId) ||
                    (cleanActiveToken.isNotEmpty() && acc.token == cleanActiveToken)
            }
                .thenBy { acc -> if (acc.status == AccountStatus.VALID) 0 else 1 }
                .thenByDescending { it.lastUsedAt }
                .thenByDescending { it.addedAt }
        )
    }

    fun findByUserId(userId: String): SavedAccount? = platformSynchronized(lock) {
        accounts.firstOrNull { it.user.id == userId }
    }

    fun findByToken(token: String): SavedAccount? {
        val clean = token.trim()
        if (clean.isEmpty()) return null
        return platformSynchronized(lock) {
            accounts.firstOrNull { it.token == clean }
        }
    }

    fun addAccount(token: String, user: User) {
        addOrUpdateAccount(token = token, user = user, markActive = true)
    }

    /**
     * Inserts or updates an account keyed by [user.id].
     * Returns `true` if this updated an existing user record, `false` if newly added.
     */
    fun addOrUpdateAccount(
        token: String,
        user: User,
        markActive: Boolean = true,
        nowMs: Long = clockMs()
    ): Boolean {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty() || user.id.isBlank()) return false
        return platformSynchronized(lock) {
            // Remove any stale binding where another userId previously held this exact token
            accounts.removeAll { it.user.id != user.id && it.token == cleanToken }

            val existingIndex = accounts.indexOfFirst { it.user.id == user.id }
            val updated: Boolean
            if (existingIndex != -1) {
                val prev = accounts[existingIndex]
                accounts[existingIndex] = prev.copy(
                    token = cleanToken,
                    user = user,
                    lastUsedAt = if (markActive) nowMs else prev.lastUsedAt,
                    addedAt = if (prev.addedAt > 0L) prev.addedAt else nowMs,
                    status = AccountStatus.VALID
                )
                updated = true
            } else {
                accounts.add(
                    SavedAccount(
                        token = cleanToken,
                        user = user,
                        lastUsedAt = if (markActive) nowMs else 0L,
                        addedAt = nowMs,
                        status = AccountStatus.VALID
                    )
                )
                updated = false
            }
            saveLocked()
            updated
        }
    }

    fun markAccountActive(userId: String, nowMs: Long = clockMs()) {
        if (userId.isBlank()) return
        platformSynchronized(lock) {
            val idx = accounts.indexOfFirst { it.user.id == userId }
            if (idx != -1) {
                accounts[idx] = accounts[idx].copy(
                    lastUsedAt = nowMs,
                    status = AccountStatus.VALID
                )
                saveLocked()
            }
        }
    }

    /**
     * Marks an account as needing re-authentication without deleting its profile metadata,
     * and scrubs its dead token so it cannot be re-sent accidentally.
     */
    fun markAccountExpired(token: String? = null, userId: String? = null): SavedAccount? {
        val cleanToken = token?.trim().orEmpty()
        return platformSynchronized(lock) {
            val idx = accounts.indexOfFirst { acc ->
                // A late rejection for a rotated token must not erase the replacement.
                if (cleanToken.isNotEmpty()) {
                    acc.token == cleanToken && (userId.isNullOrBlank() || acc.user.id == userId)
                } else {
                    !userId.isNullOrBlank() && acc.user.id == userId
                }
            }
            if (idx == -1) return@platformSynchronized null
            val updated = accounts[idx].copy(
                token = "",
                status = AccountStatus.REAUTH_REQUIRED
            )
            accounts[idx] = updated
            saveLocked()
            updated
        }
    }

    fun removeAccountByUserId(userId: String): SavedAccount? {
        if (userId.isBlank()) return null
        return platformSynchronized(lock) {
            val idx = accounts.indexOfFirst { it.user.id == userId }
            if (idx == -1) return@platformSynchronized null
            val removed = accounts.removeAt(idx)
            saveLocked()
            removed
        }
    }

    fun removeAccount(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        platformSynchronized(lock) {
            if (accounts.removeAll { it.token == clean }) {
                saveLocked()
            }
        }
    }

    /**
     * Picks the most recently used valid account excluding the specified user/token.
     */
    fun fallbackValidAccount(
        excludingUserId: String? = null,
        excludingToken: String? = null
    ): SavedAccount? {
        val cleanExcluded = excludingToken?.trim().orEmpty()
        return snapshot()
            .asSequence()
            .filter { it.status == AccountStatus.VALID && it.token.isNotBlank() }
            .filter { acc ->
                (excludingUserId.isNullOrBlank() || acc.user.id != excludingUserId) &&
                    (cleanExcluded.isEmpty() || acc.token != cleanExcluded)
            }
            .sortedWith(compareByDescending<SavedAccount> { it.lastUsedAt }.thenByDescending { it.addedAt })
            .firstOrNull()
    }
}
