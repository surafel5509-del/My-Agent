package com.myaiphone.agent.plan

import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind

/**
 * Bounded, explicit recovery. Irreversible failures are never retried blindly:
 * a level-3 action that already reached the provider is surfaced to the user.
 */
object RetryPolicy {

    const val MAX_ATTEMPTS = 3

    fun isRetryable(error: AppError): Boolean = when (error.kind) {
        ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.RATE_LIMIT -> true
        ErrorKind.PROVIDER -> (error.httpCode ?: 0) >= 500
        else -> false
    }

    fun delayMs(attempt: Int): Long {
        val safe = attempt.coerceIn(1, 5)
        val raw = 400L * (1L shl (safe - 1))
        return raw.coerceAtMost(3_200L)
    }

    /** A retry is only allowed while attempts remain AND the failure is recoverable. */
    fun shouldRetry(error: AppError, attempt: Int, maxAttempts: Int = MAX_ATTEMPTS): Boolean =
        attempt < maxAttempts && isRetryable(error)

    fun userMessage(error: AppError, attempts: Int): String = when {
        !isRetryable(error) -> "Stopped: ${error.message}"
        attempts >= MAX_ATTEMPTS -> "Gave up after $attempts attempts: ${error.message}"
        else -> "Retrying after a temporary failure (${error.message})"
    }
}
