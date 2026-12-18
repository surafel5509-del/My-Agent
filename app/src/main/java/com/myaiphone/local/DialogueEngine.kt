package com.myaiphone.local

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small talk without another AI model.
 *
 * Needle 3 is a tool-calling / extraction model, not a chat model, so ordinary
 * conversational turns are answered from local templates plus a tiny dialogue state.
 * Anything that looks like a command is *not* handled here — it is handed to the
 * model/tool layer so the app never pretends to have understood something.
 */
class DialogueEngine {

    data class Context(
        val now: Date = Date(),
        val modelReady: Boolean = false,
        val language: String = "auto",
        val userName: String? = null
    )

    data class Reply(val text: String, val handled: Boolean = true, val hint: String? = null)

    private val greetings = listOf("hi", "hello", "hey", "yo", "selam", "ሰላም", "ሰላም ነህ", "ሰላም ነሽ")
    private val thanks = listOf("thanks", "thank you", "thx", "አመሰግናለሁ", "ኣመሰግናለሁ")
    private val farewells = listOf("bye", "goodbye", "see you", "ደህና ሁን", "ቻው")

    /** Returns a template reply, or `handled = false` when the model/tools must decide. */
    fun reply(text: String, context: Context = Context()): Reply {
        val normalized = text.trim().lowercase().trimEnd('!', '.', '?', '።', '፧')
        if (normalized.isEmpty()) return Reply(offlineLine(context), true)

        if (greetings.any { normalized == it || normalized.startsWith("$it ") }) {
            val name = context.userName?.takeIf { it.isNotBlank() }
            return Reply(if (name != null) "Hello, $name. " + capabilityLine(context) else "Hello. " + capabilityLine(context))
        }
        if (thanks.any { normalized.contains(it) }) {
            return Reply("You are welcome. Nothing left running.")
        }
        if (farewells.any { normalized == it || normalized.startsWith("$it ") }) {
            return Reply("Goodbye. Everything I run stays on this device.")
        }
        if (matches(normalized, "who are you", "what are you")) {
            return Reply(
                "I am MY AI PHONE. Intent, tool choice and extraction run on Needle 3 on this phone; " +
                    "conversation like this one comes from local templates, not a second model."
            )
        }
        if (matches(normalized, "are you online", "do you need internet", "offline", "without internet")) {
            return Reply(
                "I work offline once Needle 3 is installed: intent, tool calls and memory search all run here. " +
                    "Only downloading the model needs a connection."
            )
        }
        if (matches(normalized, "what can you do", "help", "capabilities", "commands")) {
            return Reply(capabilityLine(context))
        }
        if (matches(normalized, "what time", "time is it", "ስንት ሰዓት")) {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(context.now)
            return Reply("It is $time on this device.")
        }
        if (matches(normalized, "what date", "what day", "today")) {
            val date = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(context.now)
            return Reply("Today is $date.")
        }
        return Reply("", handled = false, hint = "Not a conversational turn; the tool layer decides.")
    }

    fun capabilityLine(context: Context): String = buildString {
        append("I can open apps, change supported settings, read the screen you allow, read notifications you allow, ")
        append("and answer from local memory.")
        if (!context.modelReady) {
            append(" Needle 3 is not installed yet, so tool commands are limited to the built-in shortcuts until it is.")
        }
    }

    fun offlineLine(context: Context): String =
        if (context.modelReady) {
            "Needle 3 is loaded. Ask me to do something on the phone."
        } else {
            "No model is loaded. Install needle3.cact to run intent and tool calls on this device."
        }

    private fun matches(input: String, vararg phrases: String): Boolean =
        phrases.any { input == it || input.contains(it) }
}
