package com.myaiphone.ai

import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import com.myaiphone.data.remote.Http
import com.myaiphone.data.remote.SupabaseAuth
import com.myaiphone.data.remote.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Authenticated client for the Supabase Edge Functions that act as the secure AI
 * gateway. The Android app never holds provider API keys.
 */
class EdgeClient(
    private val config: SupabaseConfig,
    private val auth: SupabaseAuth
) {

    suspend fun fetchModels(provider: Provider): ModelCatalog = withContext(Dispatchers.IO) {
        val token = requireToken()
        val url = "${config.functionsBase}/ai-models?provider=${provider.id}"
        val request = Request.Builder()
            .url(url)
            .get()
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Accept", "application/json")
            .build()
        try {
            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw AppException(errorFromGateway(resp.code, body))
                Http.json.decodeFromString<ModelCatalog>(body)
            }
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            throw AppException(Http.networkError(t))
        }
    }

    /**
     * Blocking (non-streaming) completion, used by the agent loop where the model
     * must return complete, validated tool calls before we act.
     */
    suspend fun complete(request: ChatRequest): ChatResponse = withContext(Dispatchers.IO) {
        val token = requireToken()
        val payload = Http.json.encodeToString(ChatRequest.serializer(), request.copy(stream = false))
        val httpRequest = Request.Builder()
            .url("${config.functionsBase}/ai-chat")
            .post(payload.toRequestBody(Http.JSON_MEDIA))
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Accept", "application/json")
            .build()
        try {
            Http.client.newCall(httpRequest).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw AppException(errorFromGateway(resp.code, body))
                val parsed = Http.json.decodeFromString(ChatResponse.serializer(), body)
                parsed.error?.let { throw AppException(gatewayError(it)) }
                parsed
            }
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            throw AppException(Http.networkError(t))
        }
    }

    /**
     * Streams a reply, invoking [onDelta] for each token chunk. Cancelling the
     * surrounding coroutine cancels the HTTP call (used by the Stop button).
     */
    suspend fun stream(
        request: ChatRequest,
        onDelta: suspend (String) -> Unit,
        onCallStarted: (Call) -> Unit = {}
    ): ChatResponse = withContext(Dispatchers.IO) {
        val token = requireToken()
        val payload = Http.json.encodeToString(ChatRequest.serializer(), request.copy(stream = true))
        val httpRequest = Request.Builder()
            .url("${config.functionsBase}/ai-chat")
            .post(payload.toRequestBody(Http.JSON_MEDIA))
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Accept", "text/event-stream")
            .build()

        val call = Http.client.newCall(httpRequest)
        val job = coroutineContext[Job]
        val cancellation = job?.invokeOnCompletion { if (it != null) call.cancel() }
        var accumulated = StringBuilder()
        var finishReason: String? = null
        var model: String? = null
        var usage: Usage? = null

        try {
            onCallStarted(call)
            call.execute().use { resp ->
                val body = resp.body ?: throw AppException(Http.errorFromHttp(resp.code, null))
                if (!resp.isSuccessful) {
                    throw AppException(errorFromGateway(resp.code, body.string()))
                }
                val source = body.source()
                while (true) {
                    coroutineContext.ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val event = SseParser.parseLine(line) ?: continue
                    event.error?.let { throw AppException(gatewayError(it)) }
                    event.delta?.let {
                        accumulated.append(it)
                        onDelta(it)
                    }
                    event.finishReason?.let { finishReason = it }
                    event.usage?.let { usage = it }
                    if (event.done) break
                }
            }
            // Try to read a model name from the final event payload if present.
            Log.d("stream completed, chars=${accumulated.length}")
            ChatResponse(
                content = accumulated.toString(),
                finishReason = finishReason,
                model = model,
                usage = usage
            )
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (t is IOException && call.isCanceled()) {
                throw AppException(appError(ErrorKind.CANCELLED, "Generation stopped"))
            }
            throw AppException(Http.networkError(t))
        } finally {
            cancellation?.dispose()
        }
    }

    /** Deletes the signed-in user's account through a privileged Edge Function. */
    suspend fun deleteAccount(): Boolean = withContext(Dispatchers.IO) {
        val token = requireToken()
        val request = Request.Builder()
            .url("${config.functionsBase}/delete-account")
            .post("{}".toRequestBody(Http.JSON_MEDIA))
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .build()
        runCatching {
            Http.client.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private suspend fun requireToken(): String {
        if (!config.isConfigured) {
            throw AppException(appError(ErrorKind.CONFIG, "Backend not configured"))
        }
        return auth.validAccessToken()
            ?: throw AppException(appError(ErrorKind.AUTH, "Not signed in"))
    }

    private fun errorFromGateway(code: Int, body: String): com.myaiphone.core.AppError {
        val parsed = runCatching {
            val obj = Http.json.parseToJsonElement(body).jsonObject
            obj["error"]?.jsonObject
        }.getOrNull().let { errObj: JsonObject? ->
            if (errObj == null) null else ChatError(
                kind = errObj["kind"]?.jsonPrimitive?.content ?: "unknown",
                message = errObj["message"]?.jsonPrimitive?.content ?: "",
                detail = errObj["detail"]?.jsonPrimitive?.content,
                status = code
            )
        }
        if (parsed != null) return gatewayError(parsed)
        val base = Http.errorFromHttp(code, body)
        return when (code) {
            401 -> base.copy(kind = ErrorKind.AUTH, message = "Sign in again to reach the AI gateway")
            429 -> base.copy(kind = ErrorKind.RATE_LIMIT, message = "Rate limit reached")
            else -> base
        }
    }

    private fun gatewayError(error: ChatError): com.myaiphone.core.AppError {
        val kind = when (error.kind) {
            "rate_limit" -> ErrorKind.RATE_LIMIT
            "provider_auth", "unauthorized" -> ErrorKind.AUTH
            "model_unavailable" -> ErrorKind.MODEL_UNAVAILABLE
            "config" -> ErrorKind.CONFIG
            "network" -> ErrorKind.NETWORK
            "cancelled" -> ErrorKind.CANCELLED
            "provider" -> ErrorKind.PROVIDER
            else -> ErrorKind.UNKNOWN
        }
        val message = when (kind) {
            ErrorKind.CONFIG -> error.message.ifBlank { "Provider is not configured on the server" }
            ErrorKind.AUTH -> error.message.ifBlank { "Provider rejected the request" }
            else -> error.message.ifBlank { "The AI provider returned an error" }
        }
        return appError(kind, message, error.detail, error.status)
    }
}
