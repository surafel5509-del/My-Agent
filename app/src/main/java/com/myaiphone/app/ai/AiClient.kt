package com.myaiphone.app.ai

import com.myaiphone.app.agent.ToolCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Direct HTTPS client for the official OpenAI-compatible Groq and OpenRouter APIs. */
class AiClient {
    private val io: ExecutorService = Executors.newCachedThreadPool()

    fun fetchModels(provider: AiProvider, apiKey: String?): List<ModelInfo> {
        val url = URL(provider.modelsUrl)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 35_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "MY-AI-PHONE/1.0 (Android)")
            if (!apiKey.isNullOrBlank()) setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            if (provider == AiProvider.OPENROUTER) setRequestProperty("X-Title", "MY AI PHONE")
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw apiError(status)
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(body)
            val array = root.optJSONArray("data") ?: JSONArray()
            val result = ArrayList<ModelInfo>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                val pricing = item.optJSONObject("pricing")
                val capabilities = ArrayList<String>()
                if (provider == AiProvider.OPENROUTER) {
                    item.optJSONObject("architecture")?.optJSONArray("input_modalities")?.appendValues(capabilities, "input:")
                    item.optJSONObject("architecture")?.optJSONArray("output_modalities")?.appendValues(capabilities, "output:")
                    item.optJSONArray("supported_parameters")?.appendValues(capabilities, "supports:")
                } else {
                    item.optString("owned_by").takeIf { it.isNotBlank() }?.let { capabilities.add("owner:$it") }
                    item.optLong("created", -1L).takeIf { it > 0 }?.let { capabilities.add("created:$it") }
                }
                result.add(ModelInfo(
                    id = id,
                    name = item.optString("name").takeIf { it.isNotBlank() } ?: id,
                    promptPrice = pricing?.valueString("prompt"),
                    completionPrice = pricing?.valueString("completion"),
                    contextLength = item.optInt("context_length", -1).takeIf { it > 0 },
                    capabilities = capabilities,
                    rawJson = item.toString()
                ))
            }
            return result.sortedBy { it.name.lowercase() }
        } finally {
            connection.disconnect()
        }
    }

    fun streamChat(
        provider: AiProvider,
        apiKey: String,
        modelId: String,
        messages: List<JSONObject>,
        offerPhoneTools: Boolean,
        listener: StreamListener
    ): RunningCall {
        val call = RunningCall()
        io.execute {
            var connection: HttpURLConnection? = null
            try {
                if (call.isCancelled) return@execute
                connection = (URL(provider.chatUrl).openConnection() as HttpURLConnection).also { call.connection.set(it) }
                connection.requestMethod = "POST"
                connection.connectTimeout = 20_000
                connection.readTimeout = 90_000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "text/event-stream")
                connection.setRequestProperty("User-Agent", "MY-AI-PHONE/1.0 (Android)")
                if (provider == AiProvider.OPENROUTER) connection.setRequestProperty("X-Title", "MY AI PHONE")

                val body = JSONObject().put("model", modelId).put("messages", JSONArray(messages)).put("stream", true)
                if (offerPhoneTools) {
                    body.put("tools", ToolCatalog.openAiDefinitions())
                    body.put("tool_choice", "auto")
                }
                connection.outputStream.use { output -> output.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (call.isCancelled) return@execute
                val status = connection.responseCode
                if (status !in 200..299) throw apiError(status)

                val answer = StringBuilder()
                val tools = LinkedHashMap<Int, ToolAccumulator>()
                BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                    while (!call.isCancelled) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data.isEmpty()) continue
                        if (data == "[DONE]") break
                        val event = try { JSONObject(data) } catch (_: Exception) { continue }
                        val choices = event.optJSONArray("choices") ?: continue
                        val choice = choices.optJSONObject(0) ?: continue
                        val delta = choice.optJSONObject("delta") ?: continue
                        val content = delta.opt("content")
                        if (content is String && content.isNotEmpty()) {
                            answer.append(content)
                            listener.onDelta(content)
                        } else if (content is JSONArray) {
                            for (j in 0 until content.length()) {
                                val segment = content.optJSONObject(j)?.optString("text").orEmpty()
                                if (segment.isNotEmpty()) {
                                    answer.append(segment)
                                    listener.onDelta(segment)
                                }
                            }
                        }
                        val toolDeltas = delta.optJSONArray("tool_calls")
                        if (toolDeltas != null) {
                            for (j in 0 until toolDeltas.length()) {
                                val part = toolDeltas.optJSONObject(j) ?: continue
                                val index = part.optInt("index", j)
                                val acc = tools.getOrPut(index) { ToolAccumulator() }
                                if (part.has("id")) acc.id.append(part.optString("id"))
                                val function = part.optJSONObject("function")
                                if (function != null) {
                                    if (function.has("name")) acc.name.append(function.optString("name"))
                                    if (function.has("arguments")) acc.arguments.append(function.optString("arguments"))
                                }
                            }
                        }
                    }
                }
                if (call.isCancelled) return@execute
                val calls = tools.toSortedMap().values.mapNotNull { it.toToolCall() }
                listener.onComplete(Completion(answer.toString(), calls))
            } catch (e: Exception) {
                if (!call.isCancelled) listener.onError(e.message ?: "The request could not be completed.")
            } finally {
                call.connection.getAndSet(null)?.disconnect()
                connection?.disconnect()
            }
        }
        return call
    }

    interface StreamListener {
        fun onDelta(text: String)
        fun onComplete(completion: Completion)
        fun onError(message: String)
    }

    data class Completion(val content: String, val toolCalls: List<ToolCall>)
    data class ToolCall(val id: String, val name: String, val argumentsJson: String)

    class RunningCall {
        private val cancelled = AtomicBoolean(false)
        internal val connection = AtomicReference<HttpURLConnection?>(null)
        val isCancelled: Boolean get() = cancelled.get()
        fun cancel() {
            cancelled.set(true)
            connection.getAndSet(null)?.disconnect()
        }
    }

    private data class ToolAccumulator(
        val id: StringBuilder = StringBuilder(),
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder()
    ) {
        fun toToolCall(): ToolCall? {
            val toolName = name.toString().trim()
            if (toolName.isEmpty()) return null
            val args = arguments.toString().ifBlank { "{}" }
            return ToolCall(id.toString().ifBlank { "call_${System.nanoTime()}" }, toolName, args)
        }
    }

    private fun apiError(status: Int): ApiException {
        val explanation = when (status) {
            401 -> "Authentication failed. Check the API key in Settings."
            403 -> "The provider denied this request. Check key permissions, account status, and model access."
            404 -> "The selected model or endpoint is unavailable. Refresh the model list and choose an available model."
            413 -> "The request is too large. Start a new conversation or shorten the message."
            429 -> "Rate limit reached. Wait a little and try again; provider limits depend on your account."
            in 500..599 -> "The AI provider is temporarily unavailable. Try again later."
            else -> "The provider returned HTTP $status. Check your key, model, and account access."
        }
        return ApiException(explanation, status)
    }

    class ApiException(message: String, val statusCode: Int) : Exception(message)

    private fun JSONObject.valueString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key) ?: return null
        return when (value) {
            is String -> value.takeIf { it.isNotBlank() && it != "null" }
            is Number -> value.toString()
            else -> value.toString().takeIf { it.isNotBlank() && it != "null" }
        }
    }

    private fun JSONArray.appendValues(target: MutableList<String>, prefix: String) {
        for (i in 0 until length()) {
            val value = optString(i).trim()
            if (value.isNotEmpty()) target.add(prefix + value)
        }
    }

    private val AiProvider.modelsUrl: String
        get() = when (this) {
            AiProvider.GROQ -> "https://api.groq.com/openai/v1/models"
            AiProvider.OPENROUTER -> "https://openrouter.ai/api/v1/models"
        }

    private val AiProvider.chatUrl: String
        get() = when (this) {
            AiProvider.GROQ -> "https://api.groq.com/openai/v1/chat/completions"
            AiProvider.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
        }
}
