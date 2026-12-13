package com.myaiphone.phone

data class ScreenElement(
    val index: Int,
    val text: String,
    val contentDescription: String,
    val className: String,
    val viewId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val bounds: String
) {
    val label: String
        get() = when {
            text.isNotBlank() && contentDescription.isNotBlank() -> "$text ($contentDescription)"
            text.isNotBlank() -> text
            else -> contentDescription
        }
}

data class ScreenSnapshot(
    val packageName: String,
    val windowTitle: String,
    val textBlocks: List<String>,
    val elements: List<ScreenElement>,
    val truncated: Boolean,
    val accessibilityEnabled: Boolean = true
) {
    fun toPromptContext(): String {
        val sb = StringBuilder()
        sb.appendLine("[SCREEN CONTEXT]")
        sb.appendLine("app_package: $packageName")
        if (windowTitle.isNotBlank()) sb.appendLine("window_title: $windowTitle")
        if (!accessibilityEnabled) {
            sb.appendLine("accessibility: DISABLED (no screen data available)")
        } else if (textBlocks.isEmpty() && elements.isEmpty()) {
            sb.appendLine("visible_text: (none readable — the app may block accessibility or the screen is empty)")
        } else {
            sb.appendLine("visible_text:")
            textBlocks.take(60).forEach { sb.appendLine(" - ${it.take(160)}") }
            if (elements.isNotEmpty()) {
                sb.appendLine("interactive_elements:")
                elements.take(40).forEach { el ->
                    val flags = buildList {
                        if (el.clickable) add("clickable")
                        if (el.editable) add("editable")
                        if (el.scrollable) add("scrollable")
                    }.joinToString(",")
                    sb.appendLine(" [${el.index}] \"${el.label.take(80)}\" (${el.className.substringAfterLast('.')}${
                        if (flags.isNotEmpty()) "; $flags" else ""
                    })")
                }
            }
            if (truncated) sb.appendLine("note: more content exists below/above; ask to scroll for more")
        }
        sb.appendLine("[/SCREEN CONTEXT]")
        return sb.toString()
    }
}
