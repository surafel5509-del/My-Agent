package com.myaiphone.phone.actions

import android.content.Context
import android.media.AudioManager
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import kotlin.math.roundToInt

object SoundTools {

    private val streams = listOf("media", "ring", "alarm", "notification", "system")

    private fun streamId(name: String?): Int = when (name?.lowercase()) {
        "ring", "ringtone" -> AudioManager.STREAM_RING
        "alarm" -> AudioManager.STREAM_ALARM
        "notification" -> AudioManager.STREAM_NOTIFICATION
        "system" -> AudioManager.STREAM_SYSTEM
        else -> AudioManager.STREAM_MUSIC
    }

    private fun audio(deps: ActionDeps): AudioManager =
        deps.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun all(deps: ActionDeps): List<ToolDefinition> = listOf(
        setVolume(deps), adjustVolume(deps), getVolume(deps), setRingerMode(deps)
    )

    private fun setVolume(deps: ActionDeps) = ToolDefinition(
        name = "set_volume",
        description = "Set a volume stream to a percentage (0-100). Muting is the same as 0%.",
        parameters = Schemas.obj(
            required = listOf("percent"),
            props = mapOf(
                "percent" to Schemas.integer("Target volume 0-100", 0, 100),
                "stream" to Schemas.string("Audio stream", enum = streams, defaultValue = "media")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args ->
            "Set ${args.string("stream") ?: "media"} volume to ${args.int("percent") ?: 0}%"
        },
        execute = { args ->
            val percent = args.int("percent") ?: return@ToolDefinition ToolResult.fail("No volume level provided.")
            val am = audio(deps)
            val stream = streamId(args.string("stream"))
            val max = am.getStreamMaxVolume(stream)
            if (max <= 0) return@ToolDefinition ToolResult.fail("This device does not expose that volume stream.")
            val target = (percent.coerceIn(0, 100) / 100.0 * max).roundToInt()
            runCatching { am.setStreamVolume(stream, target, 0) }
                .getOrElse { return@ToolDefinition ToolResult.fail("Android blocked the volume change: ${it.javaClass.simpleName}") }
            val now = am.getStreamVolume(stream)
            val actualPercent = (now.toDouble() / max * 100).roundToInt()
            ToolResult.ok(
                "Set the stream to $actualPercent% (level $now of $max).",
                "percent" to actualPercent.toString()
            )
        }
    )

    private fun adjustVolume(deps: ActionDeps) = ToolDefinition(
        name = "adjust_volume",
        description = "Turn the volume up or down by one step.",
        parameters = Schemas.obj(
            required = listOf("direction"),
            props = mapOf(
                "direction" to Schemas.string("Direction", enum = listOf("up", "down")),
                "stream" to Schemas.string("Audio stream", enum = streams, defaultValue = "media")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Turn ${args.string("stream") ?: "media"} volume ${args.string("direction") ?: "up"}" },
        execute = { args ->
            val am = audio(deps)
            val stream = streamId(args.string("stream"))
            val dir = if (args.string("direction")?.lowercase() == "down") {
                AudioManager.ADJUST_LOWER
            } else AudioManager.ADJUST_RAISE
            val before = am.getStreamVolume(stream)
            am.adjustStreamVolume(stream, dir, 0)
            val after = am.getStreamVolume(stream)
            if (before == after) ToolResult.ok("Already at the ${if (dir == AudioManager.ADJUST_RAISE) "maximum" else "minimum"}.")
            else ToolResult.ok("Volume ${if (after > before) "increased" else "decreased"} to level $after.")
        }
    )

    private fun getVolume(deps: ActionDeps) = ToolDefinition(
        name = "get_volume",
        description = "Read the current volume levels.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Check volume levels" },
        execute = {
            val am = audio(deps)
            val parts = streams.map { name ->
                val id = streamId(name)
                "$name=${am.getStreamVolume(id)}/${am.getStreamMaxVolume(id)}"
            }
            ToolResult.ok(parts.joinToString(", "))
        }
    )

    private fun setRingerMode(deps: ActionDeps) = ToolDefinition(
        name = "set_ringer_mode",
        description = "Switch the phone between normal, vibrate and silent ringer modes.",
        parameters = Schemas.obj(
            required = listOf("mode"),
            props = mapOf("mode" to Schemas.string("Ringer mode", enum = listOf("normal", "vibrate", "silent")))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Set the ringer to ${args.string("mode").orEmpty()}" },
        execute = { args ->
            val am = audio(deps)
            val mode = when (args.string("mode")?.lowercase()) {
                "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                "silent" -> AudioManager.RINGER_MODE_SILENT
                else -> AudioManager.RINGER_MODE_NORMAL
            }
            try {
                am.ringerMode = mode
                val now = am.ringerMode
                if (now == mode) ToolResult.ok("Ringer mode changed.")
                else ToolResult.fail("The ringer mode did not change; Do Not Disturb may be blocking it.")
            } catch (e: SecurityException) {
                ToolResult.fail("Android requires Do Not Disturb access to change the ringer mode.")
            }
        }
    )
}
