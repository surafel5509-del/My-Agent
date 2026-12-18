package com.myaiphone.local

import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolRuntime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The offline assistant: local templates for conversation, Needle 3 for intent and
 * tool selection, the existing tool registry for execution, and local memory for
 * recall. No cloud call is made anywhere in this path.
 */
class OfflineAssistant(
    private val brain: LocalBrain,
    private val tools: ToolRuntime,
    private val memory: MemoryRepository,
    private val dialogue: DialogueEngine = DialogueEngine()
) {

    enum class Kind { DIALOGUE, MEMORY, TOOL, ANSWER, NEEDS_MODEL, ERROR }

    data class Reply(
        val kind: Kind,
        val text: String,
        val toolName: String? = null,
        val verified: Boolean = false
    )

    private val history = ArrayDeque<Pair<String, String>>()

    suspend fun respond(
        input: String,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean,
        language: String = "auto"
    ): Reply {
        val text = input.trim()
        if (text.isEmpty()) return Reply(Kind.DIALOGUE, dialogue.offlineLine(context(language)))

        // 1) Deterministic conversation first: no model needed for small talk.
        val smallTalk = dialogue.reply(text, context(language))
        if (smallTalk.handled) {
            rememberTurn(text, smallTalk.text)
            return Reply(Kind.DIALOGUE, smallTalk.text)
        }

        // 2) Explicit memory commands are handled locally and verifiably.
        val intent = memoryIntent(text)
        if (intent != null) {
            val reply = when (intent) {
                is MemoryIntent.Save -> remember(intent.text)
                is MemoryIntent.Recall -> recall(intent.query)
            }
            rememberTurn(text, reply.text)
            return reply
        }

        // 3) Everything else needs Needle 3.
        if (!brain.ready) {
            val snapshot = brain.state.value
            val message = buildString {
                append("I can only do small talk and memory without the model. ")
                append(snapshot.describe())
                append(" Open On-device AI to install it; until then nothing is guessed on your behalf.")
            }
            rememberTurn(text, message)
            return Reply(Kind.NEEDS_MODEL, message)
        }

        val outcome = brain.interpret(historyForModel(text), tools.specs())
        val reply = when (outcome) {
            is NeedleOutcome.ToolCall -> execute(outcome, confirm)
            is NeedleOutcome.Answer -> Reply(Kind.ANSWER, outcome.text)
            is NeedleOutcome.Unparsable -> Reply(
                Kind.ERROR,
                "Needle 3 answered, but the result could not be read (${outcome.reason}). Raw output: ${outcome.raw.take(200)}"
            )
            is NeedleOutcome.Unavailable -> Reply(Kind.NEEDS_MODEL, outcome.reason)
        }
        rememberTurn(text, reply.text)
        return reply
    }

    suspend fun remember(text: String, kind: String = "note"): Reply {
        val vector = brain.embed(text)
        memory.remember(text, kind, vector)
        return Reply(
            Kind.MEMORY,
            if (vector != null) "Saved to local memory with an on-device embedding."
            else "Saved to local memory (keyword search only: no model for embeddings)."
        )
    }

    suspend fun recall(query: String): Reply {
        val vector = brain.embed(query)
        val hits = memory.search(query, vector)
        if (hits.isEmpty()) {
            return Reply(Kind.MEMORY, "I have nothing stored about that.")
        }
        val mode = if (hits.any { it.semantic }) "semantic" else "keyword"
        val body = hits.joinToString("\n") { hit -> "• ${hit.entry.text} (${"%.2f".format(hit.score)}, $mode)" }
        return Reply(Kind.MEMORY, "From local memory:\n$body")
    }

    private suspend fun execute(
        call: NeedleOutcome.ToolCall,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
    ): Reply {
        val definition = tools.find(call.name)
            ?: return Reply(
                Kind.ERROR,
                "Needle 3 chose \"${call.name}\", which is not in the tool registry, so nothing ran.",
                toolName = call.name
            )
        val args = coerce(definition.parameters, call.arguments)
        return when (val execution = tools.execute(definition.name, args, confirm)) {
            is Execution.Completed -> Reply(
                kind = Kind.TOOL,
                text = execution.result.message,
                toolName = definition.name,
                verified = execution.result.success
            )
            is Execution.Denied -> Reply(
                Kind.TOOL,
                "You declined ${definition.name}, so I did nothing.",
                toolName = definition.name
            )
            is Execution.Rejected -> Reply(
                Kind.ERROR,
                "I did not run ${definition.name}: ${execution.reason}",
                toolName = definition.name
            )
        }
    }

    /** Needle returns arguments as strings; restore the types the schema declares. */
    fun coerce(schema: JsonObject, arguments: Map<String, String>): JsonObject {
        val properties = schema["properties"] as? JsonObject
        val result = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
        arguments.forEach { (key, raw) ->
            val spec = properties?.get(key) as? JsonObject
            val type = (spec?.get("type") as? JsonPrimitive)?.content
            val text = raw.trim()
            result[key] = when {
                type == "integer" && text.toIntOrNull() != null ->
                    JsonPrimitive(text.toInt())
                type == "number" && text.toDoubleOrNull() != null ->
                    JsonPrimitive(text.toDouble())
                type == "boolean" && (text.equals("true", true) || text.equals("false", true)) ->
                    JsonPrimitive(text.equals("true", true))
                else -> JsonPrimitive(raw)
            }
        }
        return JsonObject(result)
    }

    private sealed class MemoryIntent {
        data class Save(val text: String) : MemoryIntent()
        data class Recall(val query: String) : MemoryIntent()
    }

    private fun memoryIntent(text: String): MemoryIntent? {
        val lower = text.lowercase()
        val rememberPrefixes = listOf("remember that ", "remember ", "note that ", "note ", "save that ", "save ")
        rememberPrefixes.forEach { prefix ->
            if (lower.startsWith(prefix)) {
                val payload = text.substring(prefix.length).trim()
                if (payload.length >= 3) return MemoryIntent.Save(payload)
            }
        }
        val recallPrefixes = listOf("what do you remember about ", "recall ", "what did i say about ")
        recallPrefixes.forEach { prefix ->
            if (lower.startsWith(prefix)) {
                val query = text.substring(prefix.length).trim()
                if (query.isNotEmpty()) return MemoryIntent.Recall(query)
            }
        }
        return null
    }

    private fun context(language: String) = DialogueEngine.Context(
        modelReady = brain.ready,
        language = language
    )

    private fun historyForModel(userText: String): List<Pair<String, String>> {
        val turns = history.takeLast(6).toMutableList()
        turns.add("user" to userText)
        return turns
    }

    private fun rememberTurn(user: String, assistant: String) {
        if (user.isNotBlank()) history.addLast("user" to user.take(1000))
        if (assistant.isNotBlank()) history.addLast("assistant" to assistant.take(1000))
        while (history.size > 12) history.removeFirst()
    }
}
