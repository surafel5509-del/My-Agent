package com.myaiphone.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.myaiphone.core.Log
import com.myaiphone.phone.ScreenElement
import com.myaiphone.phone.ScreenSnapshot
import java.util.concurrent.atomic.AtomicLong

/**
 * User-enabled accessibility service for screen assistance.
 *
 * Guarantees:
 *  - Nothing is read unless [snapshot] is explicitly requested (that happens only when
 *    the user asks the assistant something with tools enabled).
 *  - Password/secure fields are never read or written.
 *  - No screenshots, no audio, no network calls originate here.
 */
class ScreenAccessService : AccessibilityService() {

    @Volatile
    private var lastPackage: String = ""
    @Volatile
    private var lastClassName: String = ""
    val changeCounter = AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = serviceInfo?.apply {
            eventTypes = AccessibilityEvent.TYPES_ALL_MASK and (
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_VIEW_FOCUSED
                )
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            notificationTimeout = 150
        }
        Log.i("ScreenAccessService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            e.packageName?.let { lastPackage = it.toString() }
            e.className?.let { lastClassName = it.toString() }
        }
        changeCounter.incrementAndGet()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // ---- read-only screen understanding ----

    fun snapshot(maxNodes: Int = 140): ScreenSnapshot {
        val roots = activeRoots()
        val textBlocks = LinkedHashSet<String>()
        val elements = mutableListOf<ScreenElement>()
        var visited = 0
        var truncated = false

        for (root in roots) {
            val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            stack.addLast(root to 0)
            while (stack.isNotEmpty()) {
                if (visited >= maxNodes) { truncated = true; break }
                val (node, depth) = stack.removeLast()
                visited++
                if (depth > 30) continue

                // Never read password or secure fields.
                @Suppress("DEPRECATION")
                val isPassword = node.isPassword
                if (!isPassword) {
                    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { textBlocks.add(it.take(200)) }
                    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { textBlocks.add(it.take(200)) }
                    if (node.isClickable || node.isEditable || node.isScrollable) {
                        elements.add(
                            node.toElement(elements.size)
                        )
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { stack.addLast(it to depth + 1) }
                }
            }
            if (visited >= maxNodes) { truncated = true; break }
        }

        val pkg = roots.firstOrNull()?.packageName?.toString() ?: lastPackage
        val title = when {
            lastClassName.isNotBlank() -> lastClassName.substringAfterLast('.')
            else -> ""
        }
        return ScreenSnapshot(
            packageName = pkg,
            windowTitle = title,
            textBlocks = textBlocks.toList(),
            elements = elements.distinctBy { it.label + it.bounds },
            truncated = truncated
        )
    }

    fun activeRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            windows?.forEach { w -> w.root?.let { roots.add(it) } }
        }
        if (roots.isEmpty()) rootInActiveWindow?.let { roots.add(it) }
        return roots
    }

    private fun AccessibilityNodeInfo.toElement(index: Int): ScreenElement {
        val rect = android.graphics.Rect()
        getBoundsInScreen(rect)
        return ScreenElement(
            index = index,
            text = text?.toString()?.take(160).orEmpty(),
            contentDescription = contentDescription?.toString()?.take(160).orEmpty(),
            className = className?.toString().orEmpty(),
            viewId = viewIdResourceName,
            clickable = isClickable,
            editable = isEditable,
            scrollable = isScrollable,
            bounds = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
        )
    }

    // ---- actions ----

    /** Finds the best matching node for [query] (text or content description). */
    fun findNode(query: String, requireEditable: Boolean = false, requireClickable: Boolean = false): AccessibilityNodeInfo? {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return null
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1
        for (root in activeRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 400) {
                val node = queue.removeFirst()
                visited++
                @Suppress("DEPRECATION")
                if (node.isPassword) continue
                val text = node.text?.toString()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val hint = runCatching { node.hintText?.toString()?.lowercase().orEmpty() }.getOrDefault("")
                val haystack = "$text $desc $hint"
                if (haystack.contains(needle)) {
                    val matchesType = (!requireEditable || node.isEditable) &&
                        (!requireClickable || node.isClickable || hasClickableAncestor(node))
                    if (matchesType) {
                        val score = when {
                            text == needle || desc == needle -> 100
                            text.startsWith(needle) || desc.startsWith(needle) -> 80
                            else -> 50
                        } + if (node.isEditable) 10 else 0
                        if (score > bestScore) {
                            bestScore = score
                            best = node
                        }
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return best
    }

    fun findByViewId(id: String): AccessibilityNodeInfo? {
        for (root in activeRoots()) {
            root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull()?.let { return it }
        }
        return null
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 4) {
            if (parent.isClickable) return true
            parent = parent.parent
            hops++
        }
        return false
    }

    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && hops < 4) {
            if (target.isClickable) return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            @Suppress("DEPRECATION")
            val parent = target.parent
            target = parent
            hops++
        }
        // Last resort: click the closest clickable ancestor of the original node.
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun setText(node: AccessibilityNodeInfo, value: String): Boolean {
        @Suppress("DEPRECATION")
        if (node.isPassword) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(direction: String): Boolean {
        val forward = direction.lowercase() != "up" && direction.lowercase() != "backward"
        // Prefer an explicit scrollable node.
        for (root in activeRoots()) {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            while (stack.isNotEmpty()) {
                val node = stack.removeFirst()
                if (node.isScrollable) {
                    return node.performAction(
                        if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    )
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return false
    }

    fun performGlobal(action: Int): Boolean = performGlobalAction(action)

    companion object {
        @Volatile
        var instance: ScreenAccessService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
