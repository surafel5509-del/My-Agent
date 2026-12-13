package com.myaiphone.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.ArrayDeque
import java.util.Locale

/** User-enabled service. It never injects gestures, records the screen, or bypasses secure windows. */
class AiAccessibilityService : AccessibilityService() {
    private val snapshotHandler = Handler(Looper.getMainLooper())
    private val expireSnapshot = Runnable {
        if (System.currentTimeMillis() - lastSnapshotAt >= SNAPSHOT_TTL_MS) {
            lastSnapshot = ""
            lastSnapshotAt = 0L
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        refreshSnapshot()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> refreshSnapshot()
        }
    }

    override fun onInterrupt() {
        // Android requested an interruption; no recording or background work is running here.
    }

    override fun onDestroy() {
        snapshotHandler.removeCallbacks(expireSnapshot)
        if (current === this) {
            current = null
            lastSnapshot = ""
            lastSnapshotAt = 0L
        }
        super.onDestroy()
    }

    /** The current accessible text remains in memory and is only requested by AgentEngine for screen-specific prompts. */
    fun screenContext(): String {
        refreshSnapshot()
        return lastSnapshot.take(MAX_CONTEXT_CHARS)
    }

    fun performApprovedGlobalAction(action: Int): Boolean = performGlobalAction(action)

    fun scrollVisible(down: Boolean): Boolean {
        val root = targetRoot() ?: return false
        val owned = ArrayList<AccessibilityNodeInfo>()
        owned.add(root)
        return try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var inspected = 0
            var acted = false
            while (queue.isNotEmpty() && inspected++ < MAX_NODES && !acted) {
                val node = queue.removeFirst()
                if (node.isScrollable) {
                    val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    acted = node.performAction(action)
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    owned.add(child)
                    queue.addLast(child)
                }
            }
            acted
        } catch (_: Exception) {
            false
        } finally {
            recycle(owned)
        }
    }

    fun clickVisibleLabel(label: String): Boolean {
        val query = label.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return false
        val root = targetRoot() ?: return false
        val owned = ArrayList<AccessibilityNodeInfo>()
        owned.add(root)
        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val candidates = ArrayList<AccessibilityNodeInfo>()
            queue.add(root)
            var inspected = 0
            while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
                val node = queue.removeFirst()
                val text = node.text?.toString().orEmpty().trim().lowercase(Locale.ROOT)
                val description = node.contentDescription?.toString().orEmpty().trim().lowercase(Locale.ROOT)
                if (text == query || description == query) candidates.add(node)
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    owned.add(child)
                    queue.addLast(child)
                }
            }
            val clickable = candidates.filter { it.isClickable }
            val chosen = when {
                clickable.size == 1 -> clickable.single()
                clickable.isEmpty() && candidates.size == 1 -> candidates.single()
                else -> return false
            }
            var target: AccessibilityNodeInfo? = chosen
            var climbs = 0
            while (target != null && !target.isClickable && climbs++ < 4) {
                target = target.parent
                target?.let(owned::add)
            }
            return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        } catch (_: Exception) {
            return false
        } finally {
            recycle(owned)
        }
    }

    fun typeIntoFocusedField(text: String): Boolean {
        if (text.length > MAX_TEXT_LENGTH) return false
        val root = targetRoot() ?: return false
        var target: AccessibilityNodeInfo? = null
        return try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) target = focused
            else {
                focused?.takeIf { it !== root }?.recycle()
                target = findEditable(root)
            }
            val editable = target ?: return false
            if (editable.isPassword) return false
            val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            false
        } finally {
            target?.takeIf { it !== root }?.recycle()
            root.recycle()
        }
    }

    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val owned = ArrayList<AccessibilityNodeInfo>()
        queue.add(root)
        var found: AccessibilityNodeInfo? = null
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isFocused) {
                found = node
                break
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                owned.add(child)
                queue.addLast(child)
            }
        }
        owned.forEach { if (it !== found) runCatching { it.recycle() } }
        return found
    }

    /** Prefer an underlying application window when the overlay itself has focus. */
    private fun targetRoot(): AccessibilityNodeInfo? {
        var fallback: AccessibilityNodeInfo? = null
        try {
            for (window in windows) {
                val root = window.root ?: continue
                val isOtherApp = window.type == AccessibilityWindowInfo.TYPE_APPLICATION && root.packageName?.toString() != packageName
                if (isOtherApp && window.isActive) {
                    fallback?.recycle()
                    return root
                }
                if (isOtherApp && fallback == null) fallback = root else root.recycle()
            }
            return fallback ?: rootInActiveWindow
        } catch (_: Exception) {
            fallback?.recycle()
            return rootInActiveWindow
        }
    }

    private fun refreshSnapshot() {
        val root = try { targetRoot() } catch (_: Exception) { null }
        if (root == null) {
            replaceSnapshot("")
            return
        }
        val owned = ArrayList<AccessibilityNodeInfo>()
        owned.add(root)
        try {
            val lines = ArrayList<String>()
            val seen = HashSet<String>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var inspected = 0
            var totalChars = 0
            while (queue.isNotEmpty() && inspected++ < MAX_NODES && totalChars < MAX_CONTEXT_CHARS) {
                val node = queue.removeFirst()
                val value = if (node.isPassword) null else sequenceOf(node.text?.toString(), node.contentDescription?.toString())
                    .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
                    .firstOrNull()
                if (value != null && seen.add(value) && value.length < MAX_CONTEXT_CHARS) {
                    lines.add(value)
                    totalChars += value.length
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    owned.add(child)
                    queue.addLast(child)
                }
            }
            replaceSnapshot(lines.joinToString("\n").take(MAX_CONTEXT_CHARS))
        } catch (_: Exception) {
            replaceSnapshot("")
        } finally {
            recycle(owned)
        }
    }

    private fun replaceSnapshot(text: String) {
        lastSnapshot = text
        lastSnapshotAt = if (text.isEmpty()) 0L else System.currentTimeMillis()
        snapshotHandler.removeCallbacks(expireSnapshot)
        if (text.isNotEmpty()) snapshotHandler.postDelayed(expireSnapshot, SNAPSHOT_TTL_MS)
    }

    private fun recycle(nodes: List<AccessibilityNodeInfo>) {
        val recycled = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>())
        nodes.forEach { node -> if (recycled.add(node)) runCatching { node.recycle() } }
    }

    companion object {
        @Volatile var current: AiAccessibilityService? = null
            private set

        @Volatile private var lastSnapshot: String = ""
        @Volatile private var lastSnapshotAt: Long = 0L
        const val GLOBAL_BACK = AccessibilityService.GLOBAL_ACTION_BACK
        const val GLOBAL_HOME = AccessibilityService.GLOBAL_ACTION_HOME
        const val GLOBAL_RECENTS = AccessibilityService.GLOBAL_ACTION_RECENTS
        private const val MAX_CONTEXT_CHARS = 2500
        private const val MAX_TEXT_LENGTH = 500
        private const val MAX_NODES = 250
        private const val SNAPSHOT_TTL_MS = 30_000L

        fun currentScreenContext(): String {
            val service = current ?: return ""
            if (System.currentTimeMillis() - lastSnapshotAt > SNAPSHOT_TTL_MS) {
                lastSnapshot = ""
                lastSnapshotAt = 0L
            }
            val text = service.screenContext()
            return if (System.currentTimeMillis() - lastSnapshotAt <= SNAPSHOT_TTL_MS) text.take(MAX_CONTEXT_CHARS) else ""
        }
    }
}
