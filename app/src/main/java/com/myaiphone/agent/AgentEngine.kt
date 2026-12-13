package com.myaiphone.agent

import com.myaiphone.ai.ChatRequest
import com.myaiphone.ai.ChatResponse
import com.myaiphone.ai.Provider
import com.myaiphone.ai.WireMessage
import com.myaiphone.ai.WireToolCall
import com.myaiphone.core.AppError
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import com.myaiphone.phone.Execution
import com.myaiphone.phone.PhoneActionManager
import com.myaiphone.phone.ScreenSnapshot
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Anything that can stream a completion (real gateway in the app, fake in tests). */
interface AiGateway {
    suspend fun stream(
        request: ChatRequest,
        onDelta: (String) -> Unit
    ): ChatResponse
}

data class AgentConfig(
    val provider: Provider,
    val model: String,
    val toolsEnabled: Boolean,
    val maxSteps: Int = 5,
    val language: String = "auto"
)

/**
 * The assistant's brain-side loop:
 * understand → ask for screen context when useful → call one allowlisted tool at a
 * time → verify the real result → explain what actually happened.
 *
 * The model can never execute code: it can only name tools from [PhoneActionManager]'s
 * allowlist, and every argument is schema-validated before Android sees it.
 */
class AgentEngine(
    private val gateway: AiGateway,
    private val tools: PhoneActionManager
) {

    suspend fun run(
        config: AgentConfig,
        history: List<WireMessage>,
        userText: String,
        screenContext: ScreenSnapshot?,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean,
        onEvent: suspend (AgentEvent) -> Unit
    ) {
        val transcript = mutableListOf<WireMessage>()
        transcript.add(WireMessage("system", SystemPrompts.build(config.language, config.toolsEnabled, screenContext)))
        transcript.addAll(history.takeLast(MAX_HISTORY_MESSAGES))
        transcript.add(WireMessage("user", userText))

        val actions = mutableListOf<ActionRecord>()
        val toolSpecs = if (config.toolsEnabled) tools.specs().map { it.toWire() } else emptyList()

        var step = 0
        while (step < config.maxSteps) {
            step++
            val builder = StringBuilder()
            val response = try {
                gateway.stream(
                    ChatRequest(
                        provider = config.provider.id,
                        model = config.model,
                        messages = transcript.toList(),
                        tools = toolSpecs.takeIf { it.isNotEmpty() },
                        stream = true,
                        temperature = 0.4,
                        screenContext = screenContext?.toPromptContext()
                    )
                ) { delta ->
                    builder.append(delta)
                    onEvent(AgentEvent.Delta(delta))
                }
            } catch (e: AppException) {
                onEvent(AgentEvent.Failed(e.error))
                return
            } catch (t: kotlinx.coroutines.CancellationException) {
                onEvent(AgentEvent.Stopped)
                return
            } catch (t: Throwable) {
                onEvent(AgentEvent.Failed(appError(ErrorKind.UNKNOWN, t.message ?: "Unexpected failure")))
                return
            }

            val toolCalls = response.toolCalls.orEmpty()
            val assistantText = response.content ?: builder.toString()

            if (toolCalls.isEmpty()) {
                if (assistantText.isBlank()) {
                    onEvent(
                        AgentEvent.Failed(
                            appError(
                                ErrorKind.PROVIDER,
                                "The model returned an empty reply. Try again or pick another model."
                            )
                        )
                    )
                } else {
                    onEvent(AgentEvent.Completed(assistantText, actions.toList()))
                }
                return
            }

            // Record the assistant turn (including its tool calls) so the next request
            // stays coherent for providers that require tool_call pairing.
            transcript.add(
                WireMessage(
                    role = "assistant",
                    content = assistantText,
                    toolCalls = toolCalls
                )
            )

            if (assistantText.isNotBlank()) {
                // Keep partial narration visible; the final text comes after tool results.
                Log.d("assistant narrated ${assistantText.length} chars before tool call")
            }

            for (call in toolCalls) {
                if (!config.toolsEnabled) {
                    transcript.add(
                        WireMessage(
                            role = "tool",
                            content = "Error: phone actions are disabled by the user.",
                            toolCallId = call.id,
                            name = call.function.name
                        )
                    )
                    continue
                }
                val parsedArgs = parseArguments(call)
                if (parsedArgs == null) {
                    transcript.add(
                        WireMessage(
                            role = "tool",
                            content = "Error: arguments were not valid JSON.",
                            toolCallId = call.id,
                            name = call.function.name
                        )
                    )
                    continue
                }

                val def = tools.find(call.function.name)
                if (def == null) {
                    transcript.add(
                        WireMessage(
                            role = "tool",
                            content = "Error: tool \"${call.function.name}\" is not available.",
                            toolCallId = call.id,
                            name = call.function.name
                        )
                    )
                    continue
                }

                val summary = tools.describe(def.name, parsedArgs)
                if (def.risk == com.myaiphone.phone.RiskLevel.SENSITIVE) {
                    onEvent(AgentEvent.AwaitingConfirmation(def.name, summary))
                }
                onEvent(AgentEvent.ToolStarted(def.name, summary))

                val execution = tools.execute(
                    name = def.name,
                    args = parsedArgs,
                    confirm = { d, a -> confirm(d, a) }
                )
                when (execution) {
                    is Execution.Completed -> {
                        val r = execution.result
                        onEvent(AgentEvent.ToolFinished(def.name, r.message, r.success))
                        actions.add(ActionRecord(def.name, summary, r.success, r.message))
                        transcript.add(
                            WireMessage(
                                role = "tool",
                                content = buildString {
                                    append(if (r.success) "SUCCESS: " else "FAILED: ")
                                    append(r.message)
                                    if (r.data.isNotEmpty()) {
                                        append(" | data: ")
                                        append(r.data.entries.joinToString(", ") { "${it.key}=${it.value}" })
                                    }
                                },
                                toolCallId = call.id,
                                name = def.name
                            )
                        )
                    }
                    is Execution.Denied -> {
                        val msg = "The user declined this action."
                        onEvent(AgentEvent.ToolFinished(def.name, msg, false))
                        actions.add(ActionRecord(def.name, summary, false, msg))
                        transcript.add(
                            WireMessage(role = "tool", content = "USER DECLINED: do not retry.", toolCallId = call.id, name = def.name)
                        )
                    }
                    is Execution.Rejected -> {
                        val msg = "Rejected: ${execution.reason}"
                        onEvent(AgentEvent.ToolFinished(def.name, msg, false))
                        actions.add(ActionRecord(def.name, summary, false, msg))
                        transcript.add(
                            WireMessage(role = "tool", content = "REJECTED: ${execution.reason}", toolCallId = call.id, name = def.name)
                        )
                    }
                }
            }
        }

        onEvent(
            AgentEvent.Failed(
                appError(ErrorKind.UNKNOWN, "I stopped after ${config.maxSteps} steps without finishing. Try a smaller request.")
            )
        )
    }

    private fun parseArguments(call: WireToolCall): JsonObject? = runCatching {
        val raw = call.function.arguments.trim()
        if (raw.isEmpty()) JsonObject(emptyMap())
        else com.myaiphone.data.remote.Http.json.parseToJsonElement(raw).jsonObject
    }.getOrNull()

    companion object {
        const val MAX_HISTORY_MESSAGES = 24
    }
}

internal fun JsonObject.optString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
