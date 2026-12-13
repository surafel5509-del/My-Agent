package com.myaiphone.data.remote

import com.myaiphone.core.AppError
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Serializable
data class AuthUser(
    val id: String,
    val email: String? = null,
    @SerialName("email_confirmed_at") val emailConfirmedAt: String? = null,
    @SerialName("user_metadata") val userMetadata: JsonObject? = null
) {
    val displayName: String?
        get() = userMetadata?.get("full_name")?.jsonPrimitive?.contentOrNull
            ?: userMetadata?.get("name")?.jsonPrimitive?.contentOrNull
}

private typealias HeaderList = List<Pair<String, String>>

@Serializable
private data class AuthResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("expires_at") val expiresAt: Long? = null,
    @SerialName("token_type") val tokenType: String? = null,
    val user: AuthUser? = null
)

sealed class SignUpOutcome {
    data class SignedIn(val session: Session) : SignUpOutcome()
    data class VerificationRequired(val email: String) : SignUpOutcome()
}

/**
 * Minimal, dependency-light Supabase Auth (GoTrue) client.
 * Only the public anon/publishable key is ever used here.
 */
class SupabaseAuth(
    private val config: SupabaseConfig,
    private val store: SessionStore,
    private val client: OkHttpClient = Http.client
) {
    private val refreshMutex = Mutex()

    fun currentSession(): Session? = store.load()

    fun requireConfigured() {
        if (!config.isConfigured) {
            throw AppException(
                appError(ErrorKind.CONFIG, "Supabase is not configured", "Set SUPABASE_URL and SUPABASE_ANON_KEY")
            )
        }
    }

    suspend fun signUp(email: String, password: String, fullName: String?): SignUpOutcome =
        withContext(Dispatchers.IO) {
            requireConfigured()
            val payload = buildJsonObject {
                put("email", email.trim())
                put("password", password)
                if (!fullName.isNullOrBlank()) {
                    put("data", buildJsonObject { put("full_name", fullName.trim()) })
                }
            }
            exec(
                Request.Builder()
                    .url("${config.authBase}/signup")
                    .post(payload.toString().toRequestBody(Http.JSON_MEDIA))
                    .headers(anonHeaders())
                    .build()
            ).use { resp ->
                val body = resp.bodyString()
                if (!resp.isSuccessful) throw AppException(httpError(resp.code, body))
                val parsed = parseAuth(body)
                val session = parsed?.toSession()
                if (session != null) {
                    store.save(session)
                    SignUpOutcome.SignedIn(session)
                } else {
                    SignUpOutcome.VerificationRequired(email.trim())
                }
            }
        }

    suspend fun signIn(email: String, password: String): Session = withContext(Dispatchers.IO) {
        requireConfigured()
        val payload = buildJsonObject {
            put("email", email.trim())
            put("password", password)
        }
        exec(
            Request.Builder()
                .url("${config.authBase}/token?grant_type=password")
                .post(payload.toString().toRequestBody(Http.JSON_MEDIA))
                .headers(anonHeaders())
                .build()
        ).use { resp ->
            val body = resp.bodyString()
            if (!resp.isSuccessful) {
                val err = httpError(resp.code, body)
                throw AppException(err.copy(kind = mapAuthErrorKind(body, err.kind)))
            }
            val session = parseAuth(body)?.toSession()
                ?: throw AppException(appError(ErrorKind.AUTH, "Sign in failed: no session returned"))
            store.save(session)
            session
        }
    }

    suspend fun refreshSession(): Session? = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val current = store.load() ?: return@withLock null
            val payload = buildJsonObject { put("refresh_token", current.refreshToken) }
            try {
                exec(
                    Request.Builder()
                        .url("${config.authBase}/token?grant_type=refresh_token")
                        .post(payload.toString().toRequestBody(Http.JSON_MEDIA))
                        .headers(anonHeaders())
                        .build()
                ).use { resp ->
                    val body = resp.bodyString()
                    if (!resp.isSuccessful) {
                        if (resp.code == 400 || resp.code == 401) store.clear()
                        Log.w("Session refresh failed (${resp.code})")
                        return@withLock null
                    }
                    val session = parseAuth(body)?.toSession() ?: return@withLock null
                    store.save(session)
                    session
                }
            } catch (t: Throwable) {
                Log.w("Session refresh network error", t)
                null
            }
        }
    }

    /** Returns a token that is valid for at least a minute, refreshing when needed. */
    suspend fun validAccessToken(): String? {
        val session = store.load() ?: return null
        if (!session.isExpired()) return session.accessToken
        return refreshSession()?.accessToken
    }

    suspend fun user(): AuthUser? = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: return@withContext null
        exec(
            Request.Builder()
                .url("${config.authBase}/user")
                .get()
                .headers(authHeaders(token))
                .build()
        ).use { resp ->
            val body = resp.bodyString()
            if (!resp.isSuccessful) {
                if (resp.code == 401) store.clear()
                return@withContext null
            }
            runCatching { Http.json.decodeFromString<AuthUser>(body) }.getOrNull()
        }
    }

    suspend fun updatePassword(newPassword: String) = withContext(Dispatchers.IO) {
        val token = validAccessToken()
            ?: throw AppException(appError(ErrorKind.AUTH, "Not signed in"))
        val payload = buildJsonObject { put("password", newPassword) }
        exec(
            Request.Builder()
                .url("${config.authBase}/user")
                .put(payload.toString().toRequestBody(Http.JSON_MEDIA))
                .headers(authHeaders(token))
                .build()
        ).use { resp ->
            val body = resp.bodyString()
            if (!resp.isSuccessful) throw AppException(httpError(resp.code, body))
        }
    }

    suspend fun recover(email: String) = withContext(Dispatchers.IO) {
        requireConfigured()
        val payload = buildJsonObject { put("email", email.trim()) }
        exec(
            Request.Builder()
                .url("${config.authBase}/recover")
                .post(payload.toString().toRequestBody(Http.JSON_MEDIA))
                .headers(anonHeaders())
                .build()
        ).use { resp ->
            val body = resp.bodyString()
            // GoTrue returns 200 even for unknown emails; surface real failures only.
            if (!resp.isSuccessful && resp.code != 404) throw AppException(httpError(resp.code, body))
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val token = store.load()?.accessToken
        if (token != null) {
            runCatching {
                exec(
                    Request.Builder()
                        .url("${config.authBase}/logout")
                        .post(ByteArray(0).toRequestBody(null))
                        .headers(authHeaders(token))
                        .build()
                ).use { it.bodyString() }
            }
        }
        store.clear()
    }

    // ---- internals ----

    private fun anonHeaders(): HeaderList = listOf(
        "apikey" to config.anonKey,
        "Content-Type" to "application/json",
        "Accept" to "application/json"
    )

    private fun authHeaders(token: String): HeaderList = listOf(
        "apikey" to config.anonKey,
        "Authorization" to "Bearer $token",
        "Content-Type" to "application/json",
        "Accept" to "application/json"
    )

    private fun Request.Builder.headers(pairs: HeaderList): Request.Builder {
        pairs.forEach { (k, v) -> addHeader(k, v) }
        return this
    }

    private fun exec(request: Request): Response = try {
        client.newCall(request).execute()
    } catch (t: Throwable) {
        throw AppException(Http.networkError(t))
    }

    private fun Response.bodyString(): String = body?.string().orEmpty()

    private fun parseAuth(body: String): AuthResponse? = runCatching {
        Http.json.decodeFromString<AuthResponse>(body)
    }.getOrElse {
        // Signup with "user but no session" and some error bodies share this shape.
        val obj = runCatching { Http.json.parseToJsonElement(body).jsonObject }.getOrNull()
        val userEl = obj?.get("user")?.jsonObject
        if (userEl != null) {
            AuthResponse(user = runCatching {
                Http.json.decodeFromJsonElement(AuthUser.serializer(), userEl)
            }.getOrNull())
        } else null
    }

    private fun AuthResponse.toSession(): Session? {
        val token = accessToken ?: return null
        val refresh = refreshToken ?: return null
        val uid = user?.id ?: return null
        val exp = expiresAt ?: (System.currentTimeMillis() / 1000 + (expiresIn ?: 3600))
        return Session(
            accessToken = token,
            refreshToken = refresh,
            expiresAtEpochSeconds = exp,
            userId = uid,
            email = user?.email ?: "",
            displayName = user?.displayName
        )
    }

    private fun httpError(code: Int, body: String): AppError {
        val base = Http.errorFromHttp(code, body)
        val msg = extractAuthMessage(body) ?: base.message
        return base.copy(message = msg)
    }

    private fun extractAuthMessage(body: String): String? {
        val obj = runCatching { Http.json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        fun str(key: String) = obj[key]?.jsonPrimitive?.contentOrNull
        return str("msg") ?: str("error_description") ?: str("message") ?: str("error")
    }

    private fun mapAuthErrorKind(body: String, fallback: ErrorKind): ErrorKind {
        val lower = body.lowercase()
        return when {
            lower.contains("invalid login credentials") || lower.contains("invalid_grant") -> ErrorKind.AUTH
            lower.contains("email not confirmed") -> ErrorKind.AUTH
            lower.contains("already registered") || lower.contains("user_already_exists") -> ErrorKind.AUTH
            else -> fallback
        }
    }

}
