package com.myaiphone.app.agent

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Strict, locally defined phone-action allowlist. No generated code or shell is ever accepted. */
object ToolCatalog {
    data class ValidatedTool(
        val name: String,
        val args: JSONObject,
        val summary: String,
        val needsConfirmation: Boolean
    )

    private data class Field(val type: String, val description: String, val enumValues: List<String>? = null)
    private data class Spec(
        val name: String,
        val description: String,
        val fields: Map<String, Field> = emptyMap(),
        val required: Set<String> = emptySet(),
        val confirmation: Boolean = false
    )

    private val specs = listOf(
        Spec("navigate_back", "Navigate one step back in the current app."),
        Spec("navigate_home", "Go to the Android home screen."),
        Spec("open_recents", "Open Android's recent apps overview."),
        Spec("scroll_screen", "Scroll the currently visible accessible list or page.", mapOf(
            "direction" to Field("string", "Scroll direction.", listOf("up", "down"))
        ), setOf("direction")),
        Spec("click_accessible", "Click one visible, accessible UI element matching its label. Never click a security or payment control without explicit user intent.", mapOf(
            "label" to Field("string", "Visible button or element label, max 120 characters.")
        ), setOf("label"), true),
        Spec("type_text", "Enter user-provided text into the currently focused, supported text field.", mapOf(
            "text" to Field("string", "Exact text to enter, maximum 500 characters.")
        ), setOf("text"), true),
        Spec("launch_app", "Launch an installed app by its visible app name.", mapOf(
            "name" to Field("string", "Installed application name, max 80 characters.")
        ), setOf("name"), true),
        Spec("open_camera", "Open the device camera app."),
        Spec("open_gallery", "Open an Android image picker. The user chooses any image."),
        Spec("open_calculator", "Open an installed calculator app if available."),
        Spec("open_settings", "Open an Android settings page; this does not silently change settings.", mapOf(
            "section" to Field("string", "Settings page.", listOf("general", "wifi", "bluetooth", "network", "mobile_network", "hotspot", "airplane", "display", "apps", "accessibility"))
        ), setOf("section")),
        Spec("set_media_volume", "Set the media stream volume to a percentage.", mapOf(
            "percent" to Field("integer", "Volume from 0 to 100.")
        ), setOf("percent"), true),
        Spec("adjust_media_volume", "Raise or lower media volume by one system step.", mapOf(
            "direction" to Field("string", "up or down.", listOf("up", "down"))
        ), setOf("direction"), true),
        Spec("set_ringer_mode", "Set the phone ringer to normal, vibrate, or silent where Android policy access permits.", mapOf(
            "mode" to Field("string", "Ringer mode.", listOf("normal", "vibrate", "silent"))
        ), setOf("mode"), true),
        Spec("toggle_wifi", "Request Wi-Fi on or off where Android allows it; otherwise open Wi-Fi settings.", mapOf(
            "enabled" to Field("boolean", "Whether Wi-Fi should be enabled.")
        ), setOf("enabled"), true),
        Spec("toggle_bluetooth", "Request Bluetooth on or off where Android allows it; otherwise open Bluetooth settings.", mapOf(
            "enabled" to Field("boolean", "Whether Bluetooth should be enabled.")
        ), setOf("enabled"), true),
        Spec("set_flashlight", "Turn the camera torch on or off if permission and hardware are available.", mapOf(
            "enabled" to Field("boolean", "Whether the flashlight should be on.")
        ), setOf("enabled"), true),
        Spec("set_brightness", "Set system brightness if the user has granted the special write-settings permission.", mapOf(
            "percent" to Field("integer", "Brightness from 1 to 100.")
        ), setOf("percent"), true),
        Spec("create_alarm", "Open the system alarm UI prefilled with the requested time; the user confirms/saves it there.", mapOf(
            "hour" to Field("integer", "Hour from 0 to 23."),
            "minute" to Field("integer", "Minute from 0 to 59."),
            "label" to Field("string", "Optional alarm label, max 80 characters.")
        ), setOf("hour", "minute"), true),
        Spec("create_timer", "Open the system timer UI prefilled with a duration; the user confirms/starts it there.", mapOf(
            "seconds" to Field("integer", "Timer duration from 1 to 86400 seconds."),
            "label" to Field("string", "Optional timer label, max 80 characters.")
        ), setOf("seconds"), true),
        Spec("open_calendar", "Open the calendar app or an event creation screen."),
        Spec("open_dialer", "Open the dialer with an optional number. Does not place a call.", mapOf(
            "number" to Field("string", "Optional phone number, max 30 characters.")
        ), emptySet(), true),
        Spec("open_sms", "Open an SMS composer with an optional recipient and message. Does not send anything.", mapOf(
            "recipient" to Field("string", "Optional phone number, max 30 characters."),
            "message" to Field("string", "Optional message body, max 500 characters.")
        ), emptySet(), true)
    ).associateBy { it.name }

    fun openAiDefinitions(): JSONArray {
        val result = JSONArray()
        specs.values.sortedBy { it.name }.forEach { spec ->
            val properties = JSONObject()
            spec.fields.forEach { (key, field) ->
                val item = JSONObject().put("type", field.type).put("description", field.description)
                field.enumValues?.let { values -> item.put("enum", JSONArray(values)) }
                properties.put(key, item)
            }
            val parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(spec.required.toList()))
                .put("additionalProperties", false)
            result.put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", spec.name).put("description", spec.description).put("parameters", parameters)))
        }
        return result
    }

    fun isKnown(name: String): Boolean = specs.containsKey(name)

    fun shouldOfferTools(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        val cues = listOf(
            "open ", "launch ", "start camera", "open camera", "open gallery", "calculator", "settings",
            "go back", "navigate back", "go home", "home screen", "recent apps", "recents", "scroll ",
            "click ", "tap ", "press ", "type ", "enter this", "volume", "mute", "silent", "vibrate", "ringer", "wifi", "wi-fi",
            "bluetooth", "flashlight", "torch", "brightness", "alarm", "timer", "dial ", "call ",
            "sms", "text message", "turn on", "turn off", "enable ", "disable ",
            "ክፈት", "አስነሳ", "ተመለስ", "ወደ ቤት", "ጠቅ", "ጻፍ", "ድምጽ", "ዋይፋይ", "ብሉቱዝ", "ማንቂያ", "ብርሃን"
        )
        return cues.any(value::contains)
    }

    fun requestUsesScreen(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        return listOf(
            "this screen", "current screen", "on screen", "what am i looking at", "this page",
            "visible here", "current app", "read this", "what does this say", "find the button", "click ", "tap ", "scroll ", "this app",
            "አሁኑ ስክሪን", "በስክሪኑ", "በዚህ ገጽ", "የሚታየው", "ይህን አንብብ", "ጠቅ", "ወደታች"
        ).any(value::contains)
    }

    fun validate(name: String, rawArguments: String): ValidatedTool? {
        val spec = specs[name] ?: return null
        val args = try { JSONObject(rawArguments) } catch (_: Exception) { return null }
        if (args.length() > spec.fields.size) return null
        val keys = args.keys()
        while (keys.hasNext()) if (keys.next() !in spec.fields.keys) return null
        if (spec.required.any { !args.has(it) || args.isNull(it) }) return null
        for ((key, field) in spec.fields) {
            if (!args.has(key) || args.isNull(key)) continue
            val raw = args.opt(key)
            val validType = when (field.type) {
                "string" -> raw is String
                "integer" -> raw is Int || raw is Long
                "boolean" -> raw is Boolean
                else -> false
            }
            if (!validType) return null
            if (field.enumValues != null) {
                val stringValue = raw as? String ?: return null
                if (!field.enumValues.contains(stringValue)) return null
            }
            if (raw is String && raw.length > when (key) {
                "text", "message" -> 500
                "label" -> 120
                "name" -> 80
                "recipient", "number" -> 30
                else -> 120
            }) return null
        }
        if (args.has("label") && name == "click_accessible" && args.optString("label").isBlank()) return null
        if (args.has("text") && name == "type_text" && args.optString("text").isBlank()) return null
        if (args.has("name") && name == "launch_app" && args.optString("name").isBlank()) return null
        if (name == "set_media_volume" && args.optInt("percent", -1) !in 0..100) return null
        if (name == "set_brightness" && args.optInt("percent", -1) !in 1..100) return null
        if (name == "create_alarm" && (args.optInt("hour", -1) !in 0..23 || args.optInt("minute", -1) !in 0..59)) return null
        if (name == "create_timer" && args.optInt("seconds", -1) !in 1..86400) return null
        val summary = describe(name, args) ?: return null
        return ValidatedTool(name, args, summary, spec.confirmation)
    }

    private fun describe(name: String, args: JSONObject): String? = when (name) {
        "navigate_back" -> "Go back in the current app"
        "navigate_home" -> "Go to the Android home screen"
        "open_recents" -> "Open recent apps"
        "scroll_screen" -> "Scroll ${args.optString("direction")} on the current screen"
        "click_accessible" -> "Click ‘${args.optString("label").take(80)}’"
        "type_text" -> "Enter text: ‘${args.optString("text").take(500)}’"
        "launch_app" -> "Open app ‘${args.optString("name").take(80)}’"
        "open_camera" -> "Open the camera app"
        "open_gallery" -> "Open the image picker"
        "open_calculator" -> "Open the calculator app"
        "open_settings" -> "Open ${args.optString("section")} settings"
        "set_media_volume" -> "Set media volume to ${args.optInt("percent").coerceIn(0, 100)}%"
        "adjust_media_volume" -> "Turn media volume ${args.optString("direction")}"
        "set_ringer_mode" -> "Set ringer mode to ${args.optString("mode")}"
        "toggle_wifi" -> "Request Wi-Fi ${if (args.optBoolean("enabled")) "on" else "off"}"
        "toggle_bluetooth" -> "Request Bluetooth ${if (args.optBoolean("enabled")) "on" else "off"}"
        "set_flashlight" -> "Turn flashlight ${if (args.optBoolean("enabled")) "on" else "off"}"
        "set_brightness" -> "Set display brightness to ${args.optInt("percent").coerceIn(1, 100)}%"
        "create_alarm" -> "Open an alarm for %02d:%02d".format(Locale.ROOT, args.optInt("hour"), args.optInt("minute"))
        "create_timer" -> "Open a ${args.optInt("seconds")} second timer"
        "open_calendar" -> "Open calendar"
        "open_dialer" -> "Open the dialer${args.optString("number").takeIf { it.isNotBlank() }?.let { " for $it" } ?: ""}"
        "open_sms" -> "Open SMS composer${args.optString("recipient").takeIf { it.isNotBlank() }?.let { " for $it" } ?: ""}${args.optString("message").takeIf { it.isNotBlank() }?.let { " with message: ‘${it.take(500)}’" } ?: ""} (does not send)"
        else -> null
    }
}
