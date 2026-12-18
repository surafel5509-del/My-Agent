package com.myaiphone.data.remote

import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.appError
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Http {
    val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)   // streaming + slow phone networks
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun networkError(t: Throwable): AppError = when (t) {
        is java.net.SocketTimeoutException -> appError(ErrorKind.TIMEOUT, "Request timed out")
        is java.net.UnknownHostException -> appError(ErrorKind.NETWORK, "No internet connection")
        is java.net.ConnectException -> appError(ErrorKind.NETWORK, "Cannot reach the server")
        is javax.net.ssl.SSLException -> appError(ErrorKind.NETWORK, "Secure connection failed")
        is java.io.IOException -> appError(ErrorKind.NETWORK, t.message ?: "Network error")
        else -> appError(ErrorKind.UNKNOWN, t.message ?: t.javaClass.simpleName)
    }

    fun errorFromHttp(code: Int, body: String?): AppError {
        val snippet = body?.trim()?.take(400)
        val kind = when (code) {
            401, 403 -> ErrorKind.AUTH
            404 -> ErrorKind.MODEL_UNAVAILABLE
            408 -> ErrorKind.TIMEOUT
            429 -> ErrorKind.RATE_LIMIT
            in 500..599 -> ErrorKind.PROVIDER
            else -> ErrorKind.UNKNOWN
        }
        return AppError(kind, "HTTP $code", snippet, code)
    }
}
