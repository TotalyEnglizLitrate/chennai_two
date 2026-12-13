package app.chennaitwo.data

import app.chennaitwo.api.ApiException

/** Shared wait rules for everything that polls the backend. */
internal object Polling {
    const val MAX_BACKOFF_MS = 60_000L
    const val DEFAULT_RATE_LIMIT_MS = 30_000L

    /** 5 s, 10 s, 20 s ... capped at 60 s after repeated failures. */
    fun backoff(intervalMs: Long, failures: Int): Long =
        minOf(intervalMs shl (failures - 1).coerceIn(0, 10), MAX_BACKOFF_MS)

    /** A 429 waits out its `Retry-After` (plus a second); without one, 30 s. */
    fun rateLimitWait(e: ApiException): Long = (e.retryAfterSeconds?.times(1000) ?: DEFAULT_RATE_LIMIT_MS) + 1000
}
