package com.myaiphone.agent.plan

import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {

    private fun error(kind: ErrorKind, code: Int? = null) = AppError(kind, "boom", null, code)

    @Test
    fun `transient failures are retryable`() {
        assertTrue(RetryPolicy.isRetryable(error(ErrorKind.NETWORK)))
        assertTrue(RetryPolicy.isRetryable(error(ErrorKind.TIMEOUT)))
        assertTrue(RetryPolicy.isRetryable(error(ErrorKind.RATE_LIMIT)))
        assertTrue(RetryPolicy.isRetryable(error(ErrorKind.PROVIDER, 503)))
    }

    @Test
    fun `authorisation and client errors are not retried`() {
        assertFalse(RetryPolicy.isRetryable(error(ErrorKind.AUTH)))
        assertFalse(RetryPolicy.isRetryable(error(ErrorKind.CONFIG)))
        assertFalse(RetryPolicy.isRetryable(error(ErrorKind.PROVIDER, 400)))
        assertFalse(RetryPolicy.isRetryable(error(ErrorKind.PROVIDER, 404)))
    }

    @Test
    fun `backoff grows then caps`() {
        assertTrue(RetryPolicy.delayMs(1) < RetryPolicy.delayMs(2))
        assertTrue(RetryPolicy.delayMs(2) < RetryPolicy.delayMs(3))
        assertTrue(RetryPolicy.delayMs(10) <= 3_200L)
    }

    @Test
    fun `attempts are bounded`() {
        assertTrue(RetryPolicy.shouldRetry(error(ErrorKind.NETWORK), 1))
        assertFalse(RetryPolicy.shouldRetry(error(ErrorKind.NETWORK), RetryPolicy.MAX_ATTEMPTS))
        assertFalse(RetryPolicy.shouldRetry(error(ErrorKind.AUTH), 1))
    }
}
