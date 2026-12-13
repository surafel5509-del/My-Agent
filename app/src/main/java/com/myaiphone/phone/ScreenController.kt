package com.myaiphone.phone

import android.accessibilityservice.AccessibilityService
import com.myaiphone.core.Log
import com.myaiphone.service.ScreenAccessService
import kotlinx.coroutines.delay

/**
 * Facade over [ScreenAccessService] used by the agent tools. Every method reports a
 * real outcome: when accessibility is off or a window is protected, it says so.
 */
object ScreenController {

    fun isEnabled(): Boolean = ScreenAccessService.isConnected

    fun snapshot(): ToolResult {
        val service = ScreenAccessService.instance
            ?: return ToolResult(
                success = false,
                message = "Screen assistance is off. Enable MY AI PHONE in Settings > Accessibility, then try again."
            )
        return try {
            val snap = service.snapshot()
            if (snap.textBlocks.isEmpty() && snap.elements.isEmpty()) {
                ToolResult(
                    success = false,
                    message = "No readable content on this screen. The app may block accessibility or use a secure window."
                )
            } else {
                ToolResult(
                    success = true,
                    message = "Read ${snap.textBlocks.size} text blocks and ${snap.elements.size} interactive elements from ${snap.packageName.ifBlank { "the current app" }}.",
                    data = mapOf(
                        "package" to snap.packageName,
                        "textBlocks" to snap.textBlocks.size.toString(),
                        "elements" to snap.elements.size.toString()
                    )
                )
            }
        } catch (t: Throwable) {
            Log.w("snapshot failed", t)
            ToolResult.fail("Could not read the screen: ${t.javaClass.simpleName}")
        }
    }

    fun snapshotOrNull(): ScreenSnapshot? = ScreenAccessService.instance?.let {
        runCatching { it.snapshot() }.getOrNull()
    }

    suspend fun click(text: String? = null, viewId: String? = null): ToolResult {
        val service = ScreenAccessService.instance
            ?: return ToolResult.fail("Screen assistance is off, so I can't tap anything.")
        val node = when {
            !viewId.isNullOrBlank() -> service.findByViewId(viewId)
            !text.isNullOrBlank() -> service.findNode(text, requireClickable = false)
            else -> null
        } ?: return ToolResult.fail("I couldn't find \"${text ?: viewId}\" on this screen.")

        val before = service.changeCounter.get()
        val dispatched = service.clickNode(node)
        if (!dispatched) return ToolResult.fail("Found \"${text ?: viewId}\" but the app refused the tap (protected element).")

        delay(450)
        val changed = service.changeCounter.get() > before
        return ToolResult(
            success = true,
            message = buildString {
                append("Tapped \"${text ?: viewId}\"")
                append(if (changed) "." else "; the screen did not visibly change, so it may not have responded.")
            },
            data = mapOf("screenChanged" to changed.toString())
        )
    }

    suspend fun enterText(text: String, target: String? = null): ToolResult {
        val service = ScreenAccessService.instance
            ?: return ToolResult.fail("Screen assistance is off, so I can't type into fields.")
        val node = if (target.isNullOrBlank()) {
            firstEditable(service)
        } else {
            service.findNode(target, requireEditable = true)
        } ?: return ToolResult.fail(
            if (target.isNullOrBlank()) "No text field is focused or visible."
            else "I couldn't find a text field matching \"$target\"."
        )
        @Suppress("DEPRECATION")
        if (node.isPassword) return ToolResult.fail("That field is a password field. I never write into password fields.")
        val ok = service.setText(node, text)
        return if (ok) {
            ToolResult.ok("Typed the text into the field.", "characters" to text.length.toString())
        } else {
            ToolResult.fail("The field rejected the text (the app blocks programmatic input).")
        }
    }

    private fun firstEditable(service: ScreenAccessService): android.view.accessibility.AccessibilityNodeInfo? {
        val focused = service.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        for (root in service.activeRoots()) {
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 300) {
                val n = queue.removeFirst()
                visited++
                if (n.isEditable) return n
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return null
    }

    fun scroll(direction: String): ToolResult {
        val service = ScreenAccessService.instance
            ?: return ToolResult.fail("Screen assistance is off, so I can't scroll for you.")
        val ok = runCatching { service.scroll(direction) }.getOrDefault(false)
        return if (ok) ToolResult.ok("Scrolled $direction.")
        else ToolResult.fail("Nothing on this screen can be scrolled, or the app blocks it.")
    }

    fun global(action: Int, label: String): ToolResult {
        val service = ScreenAccessService.instance
            ?: return ToolResult.fail("Screen assistance is off, so I can't press $label.")
        val ok = runCatching { service.performGlobal(action) }.getOrDefault(false)
        return if (ok) ToolResult.ok("Pressed $label.")
        else ToolResult.fail("Android refused the $label action.")
    }

    fun back(): ToolResult = global(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
    fun home(): ToolResult = global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
    fun recents(): ToolResult = global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents")
    fun notifications(): ToolResult = global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications")
}
