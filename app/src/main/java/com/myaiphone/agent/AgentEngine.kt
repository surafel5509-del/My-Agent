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
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.ScreenSnapshot
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Anything that can stream a completion (real gateway in the app, fake in tests). */
interface AiGateway {
    suspend fun stream(
        request: ChatRequest,
        onDelta: suspend (String) -> Unit
    ): ChatResponse
}

data class AgentConfig(
    val provider: Provider,
    val model: String,
    val toolsEnabled: Boolean,
    val maxSteps: Int = 6,
    val language: String = "auto",
    val historyChars: Int = ContextBudget.DEFAULT_CHARS
)

/**
 * The assistant's brain-side loop (v2):
 * plan → one allowlisted tool at a time → verify the real result → report honestly.
 *
 * v2 adds: a token budget for history, automatic retry of transient transport errors
 * (only before any text reached the user), duplicate-call suppression, a hard step
 * budget with a landing prompt, and step/retry telemetry for the UI.
 *
 * The model can never execute code: it can only name tools from the allowlist, and
 * every argument is schema-validated before Android sees it.
 */
class AgentEngine(
    private val gateway: AiGateway,
    private val tools: ToolRuntime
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
        transcript.addAll(ContextBudget.trim(history, config.historyChars))
        transcript.add(WireMessage("user", userText))

        val actions = mutableListOf<ActionRecord>()
        val toolSpecs = if (config.toolsEnabled) tools.specs().map { it.toWire() } else emptyList()
        val seenCalls = HashSet<String>()

        var step = 0
        while (step < config.maxSteps) {
            step++
            onEvent(AgentEvent.Step(step, config.maxSteps))
            if (step == config.maxSteps) {
                // Last chance: ask for the answer, not another tool call.
                transcript.add(WireMessage("system", SystemPrompts.budgetWarning(config.maxSteps)))
            }

            val builder = StringBuilder()
            val response = streamWithRetry(config, transcript, toolSpecs, screenContext, builder, onEvent)
            when (response) {
                is StreamResult.Failure -> {
                    onEvent(AgentEvent.Failed(response.error))
                    return
                }
                is StreamResult.Stopped -> {
                    onEvent(AgentEvent.Stopped)
                    return
                }
                is StreamResult.Success -> Unit
            }
            val reply = (response as StreamResult.Success).response
            val toolCalls = reply.toolCalls.orEmpty()
            val assistantText = reply.content ?: builder.toString()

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
            transcript.add(WireMessage(role = "assistant", content = assistantText, toolCalls = toolCalls))
            if (assistantText.isNotBlank()) {
                Log.d("assistant narrated ${assistantText.length} chars before tool call")
            }

            for (call in toolCalls) {
                handleCall(
                    call = call,
                    config = config,
                    transcript = transcript,
                    actions = actions,
                    seenCalls = seenCalls,
                    confirm = confirm,
                    onEvent = onEvent
                )
            }
        }

        onEvent(
            AgentEvent.Failed(
                appError(
                    ErrorKind.UNKNOWN,
                    "I stopped after ${config.maxSteps} steps without finishing. Try a smaller request."
                )
            )
        )
    }

    private suspend fun handleCall(
        call: WireToolCall,
        config: AgentConfig,
        transcript: MutableList<WireMessage>,
        actions: MutableList<ActionRecord>,
        seenCalls: MutableSet<String>,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean,
        onEvent: suspend (AgentEvent) -> Unit
    ) {
        fun reply(content: String) {
            transcript.add(
                WireMessage(role = "tool", content = content, toolCallId = call.id, name = call.function.name)
            )
        }

        if (!config.toolsEnabled) {
            reply("Error: phone actions are disabled by the user.")
            return
        }
        val parsedArgs = parseArguments(call)
        if (parsedArgs == null) {
            reply("Error: arguments were not valid JSON. Send a JSON object that matches the schema.")
            return
        }
        val def = tools.find(call.function.name)
        if (def == null) {
            reply("Error: tool \"${call.function.name}\" is not available. Use only declared tools.")
            return
        }

        val signature = def.name + "|" + parsedArgs.toString()
        if (!seenCalls.add(signature)) {
            reply(
                "DUPLICATE: that exact call already ran in this turn. Do not repeat it — " +
                    "use its previous result, try a different tool, or explain the limit."
            )
            return
        }

        val summary = tools.describe(def.name, parsedArgs)
        if (def.risk == RiskLevel.SENSITIVE) {
            onEvent(AgentEvent.AwaitingConfirmation(def.name, summary))
        }
        onEvent(AgentEvent.ToolStarted(def.name, summary))

        when (val execution = tools.execute(def.name, parsedArgs) { d, a -> confirm(d, a) }) {
            is Execution.Completed -> {
                val result = execution.result
                onEvent(AgentEvent.ToolFinished(def.name, result.message, result.success))
                actions.add(ActionRecord(def.name, summary, result.success, result.message))
                reply(
                    buildString {
                        append(if (result.success) "SUCCESS: " else "FAILED: ")
                        append(result.message)
                        if (result.data.isNotEmpty()) {
                            append(" | data: ")
                            append(result.data.entries.joinToString(", ") { "${it.key}=${it.value}" })
                        }
                    }
                )
            }
            is Execution.Denied -> {
                val message = "The user declined this action."
                onEvent(AgentEvent.ToolFinished(def.name, message, false))
                actions.add(ActionRecord(def.name, summary, false, message))
                reply("USER DECLINED: do not retry, and do not ask again in this turn.")
            }
            is Execution.Rejected -> {
                val message = "Rejected: ${execution.reason}"
                onEvent(AgentEvent.ToolFinished(def.name, message, false))
                actions.add(ActionRecord(def.name, summary, false, message))
                reply("REJECTED: ${execution.reason}")
            }
        }
    }

    private sealed class StreamResult {
        data class Success(val response: ChatResponse) : StreamResult()
        data class Failure(val error: AppError) : StreamResult()
        data object Stopped : StreamResult()
    }

    /**
     * One model turn, with bounded retries for transient failures. A retry is only
     * allowed when nothing was shown to the user yet, so text can never be duplicated.
     */
    private suspend fun streamWithRetry(
        config: AgentConfig,
        transcript: List<WireMessage>,
        toolSpecs: List<com.myaiphone.ai.WireTool>,
        screenContext: ScreenSnapshot?,
        builder: StringBuilder,
        onEvent: suspend (AgentEvent) -> Unit
    ): StreamResult {
        val request = ChatRequest(
            provider = config.provider.id,
            model = config.model,
            messages = transcript.toList(),
            tools = toolSpecs.takeIf { it.isNotEmpty() },
            stream = true,
            temperature = 0.4,
            screenContext = screenContext?.toPromptContext()
        )

        var attempt = 0
        while (true) {
            builder.setLength(0)
            var emitted = false
            try {
                val response = gateway.stream(request) { delta ->
                    emitted = true
                    builder.append(delta)
                    onEvent(AgentEvent.Delta(delta))
                }
                return StreamResult.Success(response)
            } catch (c: CancellationException) {
                return StreamResult.Stopped
            } catch (e: AppException) {
                val retryable = e.error.kind == ErrorKind.NETWORK ||
                    e.error.kind == ErrorKind.TIMEOUT ||
                    (e.error.kind == ErrorKind.PROVIDER && (e.error.httpCode ?: 0) >= 500)
                if (!retryable || emitted || attempt >= MAX_RETRIES) {
                    return StreamResult.Failure(e.error)
                }
                attempt++
                onEvent(AgentEvent.Retry(attempt, e.error))
                delay(RETRY_BASE_DELAY_MS * attempt)
            } catch (t: Throwable) {
                return StreamResult.Failure(
                    appError(ErrorKind.UNKNOWN, t.message ?: "Unexpected failure")
                )
            }
        }
    }

    private fun parseArguments(call: WireToolCall): JsonObject? = runCatching {
        val raw = call.function.arguments.trim()
        if (raw.isEmpty()) JsonObject(emptyMap())
        else com.myaiphone.data.remote.Http.json.parseToJsonElement(raw).jsonObject
    }.getOrNull()

    companion object {
        const val MAX_RETRIES = 2
        const val RETRY_BASE_DELAY_MS = 350L

        /** Kept for callers/tests from v1; the budget is now token based. */
        const val MAX_HISTORY_MESSAGES = 24
    }
}

internal fun JsonObject.optString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
