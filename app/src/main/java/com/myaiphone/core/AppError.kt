package com.myaiphone.core

/** Categories of failure, so the UI can offer a specific recovery path. */
enum class ErrorKind {
    NETWORK,
    TIMEOUT,
    AUTH,
    RATE_LIMIT,
    PROVIDER,
    MODEL_UNAVAILABLE,
    CONFIG,
    PERMISSION,
    UNSUPPORTED,
    CANCELLED,
    UNKNOWN
}

data class AppError(
    val kind: ErrorKind,
    val message: String,
    val detail: String? = null,
    val httpCode: Int? = null
) {
    override fun toString(): String = "$kind: $message" + (detail?.let { " ($it)" } ?: "")
}

class AppException(val error: AppError) : Exception(error.message)

fun appError(
    kind: ErrorKind,
    message: String,
    detail: String? = null,
    httpCode: Int? = null
): AppError = AppError(kind, message, detail, httpCode)
