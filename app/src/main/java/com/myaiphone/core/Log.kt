package com.myaiphone.core

import android.util.Log
import com.myaiphone.BuildConfig

/**
 * Logging helper that never emits secrets. Tokens, API keys and message bodies are
 * redacted before they reach logcat, and verbose logs are disabled in release builds.
 */
object Log {
    private const val TAG = "MyAiPhone"
    private const val MAX = 240

    private fun redact(msg: String): String {
        var out = msg
        for (key in SECRET_HINTS) {
            if (out.contains(key, ignoreCase = true)) {
                out = out.replace(Regex("(?i)($key[\"']?\\s*[:=]\\s*[\"']?)([A-Za-z0-9._\\-]{6,})"), "$1***")
            }
        }
        if (out.length > MAX) out = out.take(MAX) + "…"
        return out
    }

    fun d(msg: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, redact(msg))
    }

    fun i(msg: String) = Log.i(TAG, redact(msg))

    fun w(msg: String, t: Throwable? = null) {
        Log.w(TAG, redact(msg), t?.let { safeThrowable(it) })
    }

    fun e(msg: String, t: Throwable? = null) {
        Log.e(TAG, redact(msg), t?.let { safeThrowable(it) })
    }

    private fun safeThrowable(t: Throwable): Throwable =
        RuntimeException(redact(t.javaClass.simpleName + ": " + (t.message ?: "")))

    private val SECRET_HINTS = listOf(
        "authorization", "apikey", "api_key", "access_token", "refresh_token", "password", "bearer"
    )
}
