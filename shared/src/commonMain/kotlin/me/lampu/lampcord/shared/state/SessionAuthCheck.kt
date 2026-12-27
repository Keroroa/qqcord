package me.lampu.lampcord.shared.state

import kotlinx.coroutines.withTimeoutOrNull
import me.lampu.lampcord.shared.api.TokenVerifyResult

enum class SessionAuthDecision { KEEP, EXPIRE, STOP_GATEWAY }

/**
 * An individual endpoint can reject a request without revoking the whole account.
 * Check /users/@me without a session-bound request attribute so a 401 cannot recurse.
 * A 4004 stops automatic gateway retries even when the identity check is inconclusive.
 */
suspend fun checkSessionRejection(
    gatewayRejected: Boolean,
    isCurrent: () -> Boolean,
    verify: suspend () -> TokenVerifyResult
): SessionAuthDecision {
    if (!isCurrent()) return SessionAuthDecision.KEEP
    val result = withTimeoutOrNull(12_000L) { verify() }
    return when {
        !isCurrent() -> SessionAuthDecision.KEEP
        result == TokenVerifyResult.InvalidToken -> SessionAuthDecision.EXPIRE
        gatewayRejected -> SessionAuthDecision.STOP_GATEWAY
        else -> SessionAuthDecision.KEEP
    }
}
