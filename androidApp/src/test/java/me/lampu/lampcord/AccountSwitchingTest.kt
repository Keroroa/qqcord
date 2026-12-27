package me.lampu.lampcord

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.lampu.lampcord.shared.api.TokenVerifyResult
import me.lampu.lampcord.shared.gateway.GatewayCloseAction
import me.lampu.lampcord.shared.gateway.gatewayCloseAction
import me.lampu.lampcord.shared.state.SessionAuthDecision
import me.lampu.lampcord.shared.state.checkSessionRejection
import me.lampu.lampcord.shared.api.UnauthorizedEvent
import me.lampu.lampcord.shared.model.GatewayPayload
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.state.AccountStatus
import me.lampu.lampcord.shared.state.SavedAccount
import me.lampu.lampcord.shared.state.TokenStore
import me.lampu.lampcord.shared.ui.qq.formatMessagePreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSwitchingTest {

    private val testJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    private fun user(id: String, name: String, display: String = name): User =
        User(id = id, username = name, global_name = display)

    @Test
    fun unauthenticatedSocketReidentifiesWithoutExpiringAccount() {
        assertEquals(GatewayCloseAction.REIDENTIFY, gatewayCloseAction(4003))
        assertEquals(GatewayCloseAction.REIDENTIFY, gatewayCloseAction(4009))
        assertEquals(GatewayCloseAction.RESUME, gatewayCloseAction(null))
        assertEquals(GatewayCloseAction.AUTH_REJECTED, gatewayCloseAction(4004))
    }

    @Test
    fun isolatedRestRejectionNeedsIdentityConfirmation() = runBlocking {
        for (result in listOf(
            TokenVerifyResult.Success(user("u1", "alice")),
            TokenVerifyResult.NetworkError("timeout"),
            TokenVerifyResult.NetworkError("HTTP 403"),
            TokenVerifyResult.RateLimited
        )) {
            assertEquals(SessionAuthDecision.KEEP, checkSessionRejection(false, { true }) { result })
            assertEquals(SessionAuthDecision.STOP_GATEWAY, checkSessionRejection(true, { true }) { result })
        }
        for (gateway in listOf(false, true)) {
            assertEquals(SessionAuthDecision.EXPIRE, checkSessionRejection(gateway, { true }) {
                TokenVerifyResult.InvalidToken
            })
        }
    }

    @Test
    fun staleRequestAndSwitchDuringVerificationCannotExpireNewSession() = runBlocking {
        assertEquals(SessionAuthDecision.KEEP, checkSessionRejection(false, { false }) {
            error("must not verify stale credentials")
        })
        var epoch = 1
        assertEquals(SessionAuthDecision.KEEP, checkSessionRejection(true, { epoch == 1 }) {
            epoch = 2
            TokenVerifyResult.InvalidToken
        })
    }

    @Test
    fun expiredOldTokenCannotWipeNewLoginForSameUser() {
        var saved = "[]"
        val store = TokenStore(testJson, { saved }, { saved = it }, { 100L })
        val alice = user("u1", "alice")
        store.addAccount("old", alice)
        store.addAccount("new", alice)
        assertNull(store.markAccountExpired(token = "old", userId = "u1"))
        assertNull(store.markAccountExpired(token = "new", userId = "u2"))
        assertEquals("new", store.findByUserId("u1")?.token)
        assertEquals(AccountStatus.VALID, store.findByUserId("u1")?.status)
        assertTrue(store.markAccountExpired(token = "new", userId = "u1")!!.isExpired)
        store.addAccount("fresh", alice)
        assertEquals(AccountStatus.VALID, store.findByUserId("u1")?.status)
    }

    @Test
    fun legacyMigrationAndCorruptEntryTolerance() {
        // Legacy format (only token + user) mixed with a corrupt entry and a blank userId entry
        val legacyJson = """
            [
              {"token":"tok_alice","user":{"id":"u1","username":"alice","global_name":"Alice"}},
              {"bad":"corrupt_entry_missing_user"},
              {"token":"tok_blank","user":{"id":"","username":"nobody"}},
              {"token":"tok_bob","user":{"id":"u2","username":"bob","global_name":"Bob"}}
            ]
        """.trimIndent()

        var persisted = legacyJson
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { 1000L }
        )

        val list = store.snapshot()
        assertEquals(2, list.size)
        assertNotNull(store.findByUserId("u1"))
        assertNotNull(store.findByUserId("u2"))
        assertEquals(AccountStatus.VALID, store.findByUserId("u1")?.status)
    }

    @Test
    fun duplicateUserRotatesTokenAndPreventsCrossUserTokenCollision() {
        var persisted = "[]"
        var now = 1000L
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { now }
        )

        val addedFirst = store.addOrUpdateAccount("tok_v1", user("u1", "alice"), markActive = true)
        assertFalse(addedFirst)

        now = 2000L
        val rotated = store.addOrUpdateAccount("tok_v2", user("u1", "alice", "Alice New"), markActive = true)
        assertTrue(rotated)
        assertEquals(1, store.snapshot().size)
        assertEquals("tok_v2", store.findByUserId("u1")?.token)
        assertEquals("Alice New", store.findByUserId("u1")?.user?.global_name)

        // If another user somehow registers the same token, old cross-user binding is evicted
        now = 3000L
        store.addOrUpdateAccount("tok_v2", user("u2", "bob"), markActive = false)
        assertNull(store.findByUserId("u1"))
        assertEquals("u2", store.findByToken("tok_v2")?.user?.id)
    }

    @Test
    fun orderedAccountsPinsActiveFirstThenMruValidThenExpired() {
        var persisted = "[]"
        var now = 1000L
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { now }
        )

        store.addOrUpdateAccount("tok_a", user("u1", "alice"), markActive = true, nowMs = 1000L)
        store.addOrUpdateAccount("tok_b", user("u2", "bob"), markActive = true, nowMs = 3000L)
        store.addOrUpdateAccount("tok_c", user("u3", "charlie"), markActive = true, nowMs = 2000L)
        store.addOrUpdateAccount("tok_d", user("u4", "dave"), markActive = true, nowMs = 4000L)
        store.markAccountExpired(userId = "u4")

        val ordered = store.orderedAccounts(activeUserId = "u1")
        assertEquals(listOf("u1", "u2", "u3", "u4"), ordered.map { it.user.id })
        assertTrue(ordered.last().isExpired)
        assertEquals("", ordered.last().token) // dead token scrubbed
    }

    @Test
    fun markExpiredPreservesProfileMetadataAndFallbackSkipsExpired() {
        var persisted = "[]"
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { 5000L }
        )

        store.addOrUpdateAccount("tok_a", user("u1", "alice", "Alice"), markActive = true, nowMs = 1000L)
        store.addOrUpdateAccount("tok_b", user("u2", "bob", "Bob"), markActive = true, nowMs = 2000L)
        store.addOrUpdateAccount("tok_c", user("u3", "carol", "Carol"), markActive = true, nowMs = 3000L)

        // Carol expires: stays in list with metadata intact, token scrubbed
        val marked = store.markAccountExpired(token = "tok_c")
        assertNotNull(marked)
        assertTrue(marked!!.isExpired)
        assertEquals("Carol", store.findByUserId("u3")?.user?.global_name)
        assertEquals("", store.findByUserId("u3")?.token)

        // Fallback excluding u1 should skip expired u3 and return u2
        val fallback = store.fallbackValidAccount(excludingUserId = "u1")
        assertEquals("u2", fallback?.user?.id)

        // Re-authenticating Carol restores VALID status and fresh token
        store.addOrUpdateAccount("tok_c_new", user("u3", "carol", "Carol"), markActive = true, nowMs = 6000L)
        assertFalse(store.findByUserId("u3")!!.isExpired)
        assertEquals("tok_c_new", store.findByUserId("u3")?.token)
    }

    @Test
    fun removeAccountByUserIdDoesNotAffectOtherAccounts() {
        var persisted = "[]"
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { 1000L }
        )

        store.addOrUpdateAccount("tok_a", user("u1", "alice"), markActive = true)
        store.addOrUpdateAccount("tok_b", user("u2", "bob"), markActive = false)

        val removed = store.removeAccountByUserId("u2")
        assertEquals("u2", removed?.user?.id)
        assertEquals(1, store.snapshot().size)
        assertEquals("u1", store.snapshot().first().user.id)
    }

    @Test
    fun previewFormatterExcludesEphemeralAndPendingMessages() {
        val alice = user("u1", "alice", "Alice")
        val normal = Message(
            id = "1001",
            channel_id = "c1",
            content = "Hello world",
            author = alice,
            timestamp = "2026-12-27T00:00:00Z"
        )
        val ephemeral = normal.copy(id = "1002", flags = 64, content = "Secret ephemeral token")
        val pending = normal.copy(id = "1003", isPending = true, content = "Unsent draft")

        assertEquals("Hello world", formatMessagePreview(normal, showSenderName = false))
        assertNull(formatMessagePreview(ephemeral, showSenderName = false))
        assertNull(formatMessagePreview(pending, showSenderName = false))
    }

    @Test
    fun savedAccountAndUnauthorizedEventRedactTokensInToString() {
        val secret = "mfa.super_secret_token_do_not_leak"
        val account = SavedAccount(token = secret, user = user("u1", "alice", "Alice"))
        val event = UnauthorizedEvent(token = secret, sessionEpoch = 42L)

        assertFalse(account.toString().contains(secret))
        assertTrue(account.toString().contains("token=***"))
        assertFalse(event.toString().contains(secret))
        assertTrue(event.toString().contains("token=***"))
    }

    @Test
    fun getAccountsReturnsImmutableSnapshotNotBackingMutableList() {
        var persisted = "[]"
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { 1000L }
        )
        store.addOrUpdateAccount("tok_a", user("u1", "alice"), markActive = true)
        val snap1 = store.getAccounts()
        store.addOrUpdateAccount("tok_b", user("u2", "bob"), markActive = false)
        val snap2 = store.getAccounts()

        assertEquals(1, snap1.size)
        assertEquals(2, snap2.size)
        assertNotEquals(snap1.size, snap2.size)
    }

    @Test
    fun gatewayPayloadCarriesSessionEpochAndAuthTokenForStaleFiltering() {
        val p1 = GatewayPayload(op = 0, t = "READY").apply {
            authToken = "tok_a"
            sessionEpoch = 1L
        }
        val p2 = GatewayPayload(op = 0, t = "READY").apply {
            authToken = "tok_a"
            sessionEpoch = 3L
        }
        // Same token after A->B->A switch still differs by sessionEpoch
        assertEquals(p1.authToken, p2.authToken)
        assertNotEquals(p1.sessionEpoch, p2.sessionEpoch)
    }

    @Test
    fun signOutRemovalByUserIdEvictsRotatedTokenSavedForSameUser() {
        var persisted = "[]"
        val store = TokenStore(
            json = testJson,
            readPersistedJson = { persisted },
            writePersistedJson = { persisted = it },
            clockMs = { 1000L }
        )
        // User A is logged in with tok_old, then saves tok_new via "仅保存" for same userId u1
        store.addOrUpdateAccount("tok_old", user("u1", "alice"), markActive = true, nowMs = 1000L)
        store.addOrUpdateAccount("tok_new", user("u1", "alice"), markActive = false, nowMs = 2000L)
        assertEquals("tok_new", store.findByUserId("u1")?.token)

        // Removing by tok_old alone would miss tok_new; removing by userId evicts it completely
        store.removeAccount("tok_old")
        assertNotNull(store.findByUserId("u1"))
        store.removeAccountByUserId("u1")
        assertNull(store.findByUserId("u1"))
        assertTrue(store.snapshot().isEmpty())
    }
}
