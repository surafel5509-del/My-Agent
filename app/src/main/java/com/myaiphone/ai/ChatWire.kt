package com.myaiphone.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class WireToolCall(
    val id: String = "",
    val type: String = "function",
    val function: WireFunction = WireFunction()
)

@Serializable
data class WireFunction(
    val name: String = "",
    val arguments: String = ""
)

@Serializable
data class WireMessage(
    val role: String,
    val content: String = "",
    @SerialName("tool_call_id") val toolCallId: String? = null,
    val name: String? = null,
    @SerialName("tool_calls") val toolCalls: List<WireToolCall>? = null
)

@Serializable
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject
) {
    fun toWire(): WireTool = WireTool(function = WireToolFunction(name, description, parameters))
}

@Serializable
data class WireTool(val type: String = "function", val function: WireToolFunction)

@Serializable
data class WireToolFunction(
    val name: String,
    val description: String,
    val parameters: JsonObject
)

@Serializable
data class ChatRequest(
    val provider: String,
    val model: String,
    val messages: List<WireMessage>,
    val tools: List<WireTool>? = null,
    val stream: Boolean = false,
    val temperature: Double? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    @SerialName("screen_context") val screenContext: String? = null
)

@Serializable
data class Usage(
    @SerialName("prompt_tokens") val promptTokens: Int? = null,
    @SerialName("completion_tokens") val completionTokens: Int? = null,
    @SerialName("total_tokens") val totalTokens: Int? = null
)

@Serializable
data class ChatError(
    val kind: String = "unknown",
    val message: String = "",
    val detail: String? = null,
    val status: Int? = null
)

@Serializable
data class ChatResponse(
    val id: String? = null,
    val model: String? = null,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<WireToolCall>? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
    val usage: Usage? = null,
    val error: ChatError? = null
)

@Serializable
data class StreamEvent(
    val delta: String? = null,
    val done: Boolean = false,
    @SerialName("finish_reason") val finishReason: String? = null,
    val error: ChatError? = null,
    @SerialName("tool_calls") val toolCalls: List<WireToolCall>? = null,
    val usage: Usage? = null
)
