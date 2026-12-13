package com.myaiphone.phone.actions

import android.accessibilityservice.AccessibilityService
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ScreenController
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult

/** Screen reading + interaction tools. Each one is a user-visible, verified action. */
object ScreenTools {

    fun all(): List<ToolDefinition> = listOf(
        getScreenContext(),
        clickElement(),
        enterText(),
        scrollScreen(),
        globalAction("press_back", "Press the Android Back button.", AccessibilityService.GLOBAL_ACTION_BACK) { ScreenController.back() },
        globalAction("press_home", "Go to the Home screen.", AccessibilityService.GLOBAL_ACTION_HOME) { ScreenController.home() },
        globalAction("press_recents", "Open the Recent apps screen.", AccessibilityService.GLOBAL_ACTION_RECENTS) { ScreenController.recents() },
        globalAction(
            "open_notifications",
            "Open the notification shade.",
            AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        ) { ScreenController.notifications() }
    )

    private fun getScreenContext() = ToolDefinition(
        name = "get_screen_context",
        description = "Read the visible text and interactive elements of the screen the user is looking at. " +
            "Use this before answering questions about what is on screen or before tapping something.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Read the current screen" },
        execute = {
            val service = com.myaiphone.service.ScreenAccessService.instance
                ?: return@ToolDefinition ToolResult.fail(
                    "Screen assistance is off. Ask the user to enable MY AI PHONE in Settings > Accessibility."
                )
            val snap = runCatching { service.snapshot() }.getOrNull()
                ?: return@ToolDefinition ToolResult.fail("Could not read this screen (protected or unavailable).")
            if (snap.textBlocks.isEmpty() && snap.elements.isEmpty()) {
                ToolResult.fail(
                    "No readable content on this screen. The app may block accessibility, or this is a secure window."
                )
            } else {
                ToolResult.ok(snap.toPromptContext())
            }
        }
    )

    private fun clickElement() = ToolDefinition(
        name = "click_element",
        description = "Tap a visible element on the current screen, identified by its text or content description.",
        parameters = Schemas.obj(
            required = listOf("text"),
            props = mapOf(
                "text" to Schemas.string("Exact or partial label of the button/link to tap"),
                "view_id" to Schemas.string("Optional view resource id when known, e.g. com.app:id/send")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Tap \"${args.string("text").orEmpty()}\"" },
        execute = { args ->
            ScreenController.click(text = args.string("text"), viewId = args.string("view_id"))
        }
    )

    private fun enterText() = ToolDefinition(
        name = "enter_text",
        description = "Type text into a field on screen. Password fields are always refused.",
        parameters = Schemas.obj(
            required = listOf("text"),
            props = mapOf(
                "text" to Schemas.string("The text to type"),
                "field" to Schemas.string("Optional label/hint of the target field. Omit to use the focused field.")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Type text into ${args.string("field")?.let { "\"$it\"" } ?: "the focused field"}" },
        execute = { args ->
            val text = args.string("text") ?: return@ToolDefinition ToolResult.fail("No text was provided.")
            ScreenController.enterText(text, args.string("field"))
        }
    )

    private fun scrollScreen() = ToolDefinition(
        name = "scroll_screen",
        description = "Scroll the current scrollable view up or down.",
        parameters = Schemas.obj(
            required = listOf("direction"),
            props = mapOf("direction" to Schemas.string("Scroll direction", enum = listOf("down", "up")))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Scroll ${args.string("direction") ?: "down"}" },
        execute = { args -> ScreenController.scroll(args.string("direction") ?: "down") }
    )

    private fun globalAction(
        name: String,
        description: String,
        action: Int,
        label: String = name,
        run: () -> ToolResult
    ) = ToolDefinition(
        name = name,
        description = description,
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Press ${name.removePrefix("press_").replace('_', ' ')}" },
        execute = { run() }
    )
}
