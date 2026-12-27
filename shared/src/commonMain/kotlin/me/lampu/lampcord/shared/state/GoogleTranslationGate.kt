package me.lampu.lampcord.shared.state

import io.ktor.http.fromHttpToGmtDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis

/** One Google queue for message translation, drafts and the connection test. */
class GoogleTranslationGate(
    private val now: () -> Long = ::getCurrentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) }
) {
    private val mutex = Mutex()
    private var nextStart = 0L
    private var blockedUntil = 0L
    private var fallbackSeconds = 30L

    private fun limited(seconds: Long): Result<String> = Result.failure(
        TranslationRateLimitedException(seconds, "Google 翻译已限流（429），请在 ${seconds} 秒后重试，或切换到 AI 翻译。")
    )

    suspend fun execute(request: suspend () -> Result<String>): Result<String> = mutex.withLock {
        val current = now()
        val remaining = blockedUntil - current
        if (remaining > 0) return@withLock limited((remaining + 999L) / 1000L)
        if (nextStart > current) wait((nextStart - current).coerceAtMost(750L))
        nextStart = now() + 750L
        val result = request()
        val error = result.exceptionOrNull()
        if (error is TranslationRateLimitedException) {
            val seconds = error.retryAfterSeconds.takeIf { it > 0 } ?: fallbackSeconds
            fallbackSeconds = (fallbackSeconds * 2).coerceAtMost(300L)
            blockedUntil = now() + seconds * 1000L
            return@withLock limited(seconds)
        }
        if (result.isSuccess) fallbackSeconds = 30L
        result
    }

    /** Retry-After may be either a delay in seconds or an HTTP date. Zero selects local backoff. */
    fun retrySeconds(header: String?): Long {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        val seconds = raw.toLongOrNull() ?: runCatching {
            (raw.fromHttpToGmtDate().timestamp - now() + 999L) / 1000L
        }.getOrNull() ?: return 0L
        return seconds.coerceIn(0L, 86_400L)
    }
}
