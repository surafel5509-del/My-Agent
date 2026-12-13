package com.myaiphone.phone.actions

import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult

object TimeTools {

    fun all(deps: ActionDeps): List<ToolDefinition> = listOf(alarm(deps), timer(deps), calendar(deps))

    private fun alarm(deps: ActionDeps) = ToolDefinition(
        name = "create_alarm",
        description = "Open the clock app to create an alarm at a given hour and minute (24-hour).",
        parameters = Schemas.obj(
            required = listOf("hour", "minute"),
            props = mapOf(
                "hour" to Schemas.integer("Hour 0-23", 0, 23),
                "minute" to Schemas.integer("Minute 0-59", 0, 59),
                "label" to Schemas.string("Optional alarm label")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args ->
            "Set an alarm for %02d:%02d".format(args.int("hour") ?: 0, args.int("minute") ?: 0)
        },
        execute = { args ->
            val hour = args.int("hour") ?: return@ToolDefinition ToolResult.fail("No hour provided.")
            val minute = args.int("minute") ?: return@ToolDefinition ToolResult.fail("No minute provided.")
            val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            args.string("label")?.takeIf { it.isNotBlank() }
                ?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            if (!IntentHelper.isResolvable(deps, intent)) {
                ToolResult.fail("No clock app on this device can create alarms.")
            } else {
                IntentHelper.launch(deps, intent, "Opened the clock to set an alarm for %02d:%02d.".format(hour, minute))
            }
        }
    )

    private fun timer(deps: ActionDeps) = ToolDefinition(
        name = "create_timer",
        description = "Open the clock app with a countdown timer.",
        parameters = Schemas.obj(
            required = listOf("seconds"),
            props = mapOf(
                "seconds" to Schemas.integer("Timer length in seconds", 1, 86_400),
                "label" to Schemas.string("Optional timer label")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Start a timer for ${args.int("seconds") ?: 0} seconds" },
        execute = { args ->
            val seconds = args.int("seconds") ?: return@ToolDefinition ToolResult.fail("No duration provided.")
            val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            args.string("label")?.takeIf { it.isNotBlank() }
                ?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            if (!IntentHelper.isResolvable(deps, intent)) {
                ToolResult.fail("No clock app on this device can start timers.")
            } else {
                IntentHelper.launch(deps, intent, "Opened the timer for $seconds seconds.")
            }
        }
    )

    private fun calendar(deps: ActionDeps) = ToolDefinition(
        name = "open_calendar",
        description = "Open the calendar app.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Open the calendar" },
        execute = {
            val eventTime = System.currentTimeMillis()
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build(),
                    "vnd.android.cursor.item/event"
                )
                .putExtra("beginTime", eventTime)
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
            when {
                IntentHelper.isResolvable(deps, main) -> IntentHelper.launch(deps, main, "Opened the calendar.")
                IntentHelper.isResolvable(deps, intent) -> IntentHelper.launch(deps, intent, "Opened the calendar.")
                else -> ToolResult.fail("No calendar app was found on this device.")
            }
        }
    )
}
