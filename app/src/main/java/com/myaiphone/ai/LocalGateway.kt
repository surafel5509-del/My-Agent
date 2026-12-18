package com.myaiphone.ai

import com.myaiphone.agent.AiGateway
import com.myaiphone.core.ApiKeys
import com.myaiphone.core.AppError
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import com.myaiphone.data.remote.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Talks to OpenRouter / Groq **directly from the device** using a key the user
 * entered in Settings. This is the optional "bring your own key" path: it needs no
 * backend at all, and the key never leaves the phone except as the provider's own
 * Authorization header.
 */
class LocalGateway(private val keys: ApiKeys) : AiGateway {

    override suspend fun stream(
        request: ChatRequest,
        onDelta: suspend (String) -> Unit
    ): ChatResponse = withContext(Dispatchers.IO) {
        val provider = Provider.fromId(request.provider)
        val key = keys.forProvider(provider)
            ?: throw AppException(appError(ErrorKind.CONFIG, "No ${provider.label} key saved"))

        val body = buildJsonObject {
            put("model", request.model)
            put("stream", true)
            putJsonArray("messages") {
                request.messages.forEach { add(Http.json.encodeToJsonElement(WireMessage.serializer(), it)) }
            }
            request.tools?.takeIf { it.isNotEmpty() }?.let { tools ->
                putJsonArray("tools") {
                    tools.forEach { add(Http.json.encodeToJsonElement(WireTool.serializer(), it)) }
                }
                put("tool_choice", "auto")
            }
            request.temperature?.let { put("temperature", it) }
            request.maxTokens?.let { put("max_tokens", it) }
        }

        val httpRequest = Request.Builder()
            .url(endpoint(provider))
            .post(body.toString().toRequestBody(Http.JSON_MEDIA))
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Accept", "text/event-stream")
            .apply {
                if (provider == Provider.OPENROUTER) {
                    addHeader("HTTP-Referer", "https://my-ai-phone.app")
                    addHeader("X-Title", "MY AI PHONE")
                }
            }
            .build()

        val call = Http.client.newCall(httpRequest)
        val job = coroutineContext[Job]
        val cancellation = job?.invokeOnCompletion { if (it != null) call.cancel() }
        val content = StringBuilder()
        val calls = sortedMapOf<Int, MutableCall>()
        var finishReason: String? = null
        var modelName: String? = request.model

        try {
            call.execute().use { resp ->
                val streamBody = resp.body ?: throw AppException(Http.errorFromHttp(resp.code, null))
                if (!resp.isSuccessful) throw AppException(errorFromProvider(resp.code, streamBody.string()))
                val source = streamBody.source()
                while (true) {
                    coroutineContext.ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                    val payload = if (trimmed.startsWith("data:")) trimmed.removePrefix("data:").trim() else continue
                    if (payload == "[DONE]") break
                    val chunk = runCatching {
                        Http.json.parseToJsonElement(payload) as? JsonObject
                    }.getOrNull() ?: continue
                    chunk["model"]?.let { if (it is JsonPrimitive) modelName = it.contentOrNull ?: modelName }
                    val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: continue
                    val delta = choice["delta"] as? JsonObject
                    val text = (delta?.get("content") as? JsonPrimitive)?.contentOrNull
                    if (!text.isNullOrEmpty()) {
                        content.append(text)
                        onDelta(text)
                    }
                    (delta?.get("tool_calls") as? JsonArray)?.forEach { raw ->
                        val tc = raw as? JsonObject ?: return@forEach
                        val index = (tc["index"] as? JsonPrimitive)?.intOrNull ?: 0
                        val entry = calls.getOrPut(index) { MutableCall() }
                        (tc["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                            ?.let { entry.id = it }
                        val fn = tc["function"] as? JsonObject
                        (fn?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                            ?.let { entry.name += it }
                        (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull
                            ?.let { entry.arguments += it }
                    }
                    (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finishReason = it }
                }
            }
            val toolCalls = calls.values
                .filter { it.name.isNotEmpty() }
                .mapIndexed { i, c ->
                    WireToolCall(
                        id = c.id.ifEmpty { "call_${i}_${System.currentTimeMillis()}" },
                        function = WireFunction(name = c.name, arguments = c.arguments.ifBlank { "{}" })
                    )
                }
            Log.d("local gateway finished, chars=${content.length}, tools=${toolCalls.size}")
            ChatResponse(
                model = modelName,
                content = content.toString(),
                toolCalls = toolCalls,
                finishReason = finishReason ?: if (toolCalls.isEmpty()) "stop" else "tool_calls"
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


    /** True when a key is stored for this provider, so catalogs can be fetched directly. */
    fun hasKey(provider: Provider): Boolean = keys.has(provider)

    /**
     * Live model catalog straight from the provider. Free status is derived exactly like
     * the server does: only when published pricing is verifiably zero.
     */
    suspend fun fetchModels(provider: Provider): ModelCatalog = withContext(Dispatchers.IO) {
        val key = keys.forProvider(provider)
        val request = Request.Builder()
            .url(
                when (provider) {
                    Provider.OPENROUTER -> "https://openrouter.ai/api/v1/models"
                    Provider.GROQ -> "https://api.groq.com/openai/v1/models"
                }
            )
            .get()
            .addHeader("Accept", "application/json")
            .apply {
                key?.let { addHeader("Authorization", "Bearer $it") }
                if (provider == Provider.OPENROUTER) {
                    addHeader("HTTP-Referer", "https://my-ai-phone.app")
                    addHeader("X-Title", "MY AI PHONE")
                }
            }
            .build()
        val raw = try {
            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw AppException(errorFromProvider(resp.code, body))
                runCatching { Http.json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            }
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            throw AppException(Http.networkError(t))
        }
        val data = (raw?.get("data") as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val models = data.mapNotNull { m ->
            val id = (m["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (id == "auto") return@mapNotNull null
            when (provider) {
                Provider.OPENROUTER -> {
                    val pricing = m["pricing"] as? JsonObject
                    val prompt = perMillion(pricing?.get("prompt"))
                    val completion = perMillion(pricing?.get("completion"))
                    val perRequest = perMillion(pricing?.get("request"))
                    val free = prompt == 0.0 && completion == 0.0 && (perRequest == null || perRequest == 0.0)
                    val params = (m["supported_parameters"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                    ModelInfo(
                        id = id,
                        name = (m["name"] as? JsonPrimitive)?.contentOrNull ?: id,
                        provider = provider.id,
                        contextLength = (m["context_length"] as? JsonPrimitive)?.intOrNull,
                        promptPricePerMillion = prompt,
                        completionPricePerMillion = completion,
                        supportsTools = params.contains("tools"),
                        free = free,
                        freeReason = if (free) "OpenRouter pricing shows $0 for this model" else null,
                        description = (m["description"] as? JsonPrimitive)?.contentOrNull
                    )
                }
                Provider.GROQ -> ModelInfo(
                    id = id,
                    name = id,
                    provider = provider.id,
                    contextLength = (m["context_window"] as? JsonPrimitive)?.intOrNull,
                    supportsTools = true,
                    free = false,
                    freeReason = null,
                    description = (m["owned_by"] as? JsonPrimitive)?.contentOrNull?.let { "Served by $it" }
                )
            }
        }
        ModelCatalog(
            provider = provider.id,
            fetchedAt = null,
            verification = if (provider == Provider.OPENROUTER) {
                FreeVerification.PRICING_METADATA.wire
            } else {
                FreeVerification.UNAVAILABLE.wire
            },
            note = if (provider == Provider.OPENROUTER) {
                "Loaded with your own key. Free means the provider's published price is $0 right now."
            } else {
                "Loaded with your own key. Groq publishes no per-model pricing, so free status is not verified."
            },
            models = models
        )
    }

    private fun perMillion(value: kotlinx.serialization.json.JsonElement?): Double? {
        val text = (value as? JsonPrimitive)?.contentOrNull ?: return null
        val number = text.toDoubleOrNull() ?: return null
        if (number.isNaN() || number.isInfinite()) return null
        return Math.round(number * 1_000_000 * 1e6) / 1e6
    }

    private class MutableCall {
        var id: String = ""
        var name: String = ""
        var arguments: String = ""
    }

    private fun endpoint(provider: Provider): String = when (provider) {
        Provider.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
        Provider.GROQ -> "https://api.groq.com/openai/v1/chat/completions"
    }

    /** Turns a provider HTTP failure into the app's error taxonomy (real causes, no guessing). */
    private fun errorFromProvider(code: Int, body: String): AppError {
        val message = runCatching {
            val obj = Http.json.parseToJsonElement(body) as? JsonObject
            val err = obj?.get("error")
            when (err) {
                is JsonObject -> (err["message"] as? JsonPrimitive)?.contentOrNull
                is JsonPrimitive -> err.contentOrNull
                else -> null
            }
        }.getOrNull().orEmpty()
        val detail = message.take(300).ifBlank { body.take(300) }
        val lower = detail.lowercase()
        return when {
            code == 401 || code == 403 ->
                appError(ErrorKind.AUTH, "The provider rejected your API key", detail, code)
            code == 429 ->
                appError(ErrorKind.RATE_LIMIT, "Rate limit reached for your key. Try again shortly.", detail, code)
            code == 404 || lower.contains("model_not_found") || lower.contains("does not exist") ->
                appError(ErrorKind.MODEL_UNAVAILABLE, "That model is not available for your key", detail, code)
            code == 402 || lower.contains("insufficient") || lower.contains("credits") ->
                appError(ErrorKind.PROVIDER, "Your provider account has no credits for this model", detail, code)
            else -> appError(ErrorKind.PROVIDER, message.ifBlank { "The provider returned an error" }, detail, code)
        }
    }
}

/**
 * Picks the transport for every request: the user's own key when one is saved for the
 * selected provider, otherwise the app's Supabase Edge Function gateway.
 */
class RoutingGateway(
    private val keys: ApiKeys,
    private val local: LocalGateway,
    private val remote: AiGateway
) : AiGateway {

    override suspend fun stream(
        request: ChatRequest,
        onDelta: suspend (String) -> Unit
    ): ChatResponse {
        val provider = Provider.fromId(request.provider)
        return if (keys.has(provider)) local.stream(request, onDelta) else remote.stream(request, onDelta)
    }

    fun isLocal(provider: Provider): Boolean = keys.has(provider)
}
