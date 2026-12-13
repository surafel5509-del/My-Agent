package com.myaiphone.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.myaiphone.app.MyAiPhoneApp
import com.myaiphone.app.agent.AgentEngine
import com.myaiphone.app.agent.PhoneActionManager
import com.myaiphone.app.agent.ToolCatalog
import com.myaiphone.app.data.ChatMessage
import com.myaiphone.app.ui.MainActivity
import com.myaiphone.app.ui.UiKit
import com.myaiphone.app.ui.UiStrings
import com.myaiphone.app.voice.VoiceController
import org.json.JSONObject

/** Android 8+ foreground service hosting a draggable TYPE_APPLICATION_OVERLAY assistant. */
class FloatingAssistantService : Service() {
    private val app: MyAiPhoneApp get() = application as MyAiPhoneApp
    private lateinit var windowManager: WindowManager
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var messagesView: LinearLayout? = null
    private var messageScroll: ScrollView? = null
    private var statusView: TextView? = null
    private var confirmationBox: LinearLayout? = null
    private var pendingConfirmation: ((Boolean) -> Unit)? = null
    private var input: EditText? = null
    private var preview = ""
    private var status = ""
    private var conversationId = -1L
    private var voiceController: VoiceController? = null
    private val phoneActions by lazy { PhoneActionManager(this) }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        voiceController = VoiceController(this, app.settings)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAssistant()
            return START_NOT_STICKY
        }
        val requested = intent?.action == ACTION_START || (intent?.action == null && app.settings.overlayWasEnabled)
        if (!requested) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) startForeground(NOTIFICATION_ID, makeNotification())
        if (!android.provider.Settings.canDrawOverlays(this)) {
            app.settings.overlayWasEnabled = false
            stopForeground(true)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        app.settings.overlayWasEnabled = true
        conversationId = app.database.ensureConversation(app.settings.currentConversationId)
        app.settings.currentConversationId = conversationId
        showBubble()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showBubble() {
        removePanel()
        if (bubble != null) return
        val p = UiKit.palette(this)
        val view = TextView(this).apply {
            text = "AI"
            textSize = 15f
            setTextColor(Color.parseColor("#06251D"))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = UiStrings.text(this@FloatingAssistantService, "bubble_help")
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(p.accent)
                setStroke(UiKit.dp(this@FloatingAssistantService, 2f), Color.WHITE)
            }
            elevation = UiKit.dp(this@FloatingAssistantService, 8f).toFloat()
        }
        val params = WindowManager.LayoutParams(
            UiKit.dp(this, 58f), UiKit.dp(this, 58f),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = UiKit.dp(this@FloatingAssistantService, 20f)
            y = UiKit.dp(this@FloatingAssistantService, 180f)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt(); val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > UiKit.dp(this, 8f)) moved = true
                    params.x = (startX + dx).coerceAtLeast(0); params.y = (startY + dy).coerceAtLeast(0)
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) expandPanel()
                    true
                }
                else -> true
            }
        }
        try {
            windowManager.addView(view, params)
            bubble = view
        } catch (_: Exception) {
            app.settings.overlayWasEnabled = false
            stopAssistant()
        }
    }

    private fun expandPanel() {
        removeBubble()
        if (panel != null) return
        conversationId = app.database.ensureConversation(app.settings.currentConversationId)
        app.settings.currentConversationId = conversationId
        val p = UiKit.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@FloatingAssistantService, 14f), UiKit.dp(this@FloatingAssistantService, 12f), UiKit.dp(this@FloatingAssistantService, 14f), UiKit.dp(this@FloatingAssistantService, 12f))
            background = rounded(p.surface, UiKit.dp(this@FloatingAssistantService, 22f), p.border, UiKit.dp(this@FloatingAssistantService, 1f))
            elevation = UiKit.dp(this@FloatingAssistantService, 14f).toFloat()
        }
        val top = UiKit.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(UiKit.text(this, "MY AI PHONE", 16f, p.text, true))
        titleBox.addView(UiKit.text(this, UiStrings.text(this, "assistant"), 11f, p.muted))
        top.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(smallControl("↗", UiStrings.text(this, "return_main")) { openMain() })
        top.addView(smallControl("–", UiStrings.text(this, "back")) { minimizePanel() })
        top.addView(smallControl("×", UiStrings.text(this, "delete")) { stopAssistant() })
        root.addView(top)
        root.addView(UiKit.space(this, 9))
        root.addView(UiKit.divider(this))
        val quickActions = UiKit.row(this)
        quickActions.addView(UiKit.button(this, tOverlay("quick_back"), compact = true) { runQuickAction("navigate_back") }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickActions.addView(UiKit.button(this, tOverlay("quick_camera"), compact = true) { runQuickAction("open_camera") }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickActions.addView(UiKit.button(this, tOverlay("quick_settings"), compact = true) { runQuickAction("open_settings", JSONObject().put("section", "general")) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(quickActions)

        val scroll = ScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val transcript = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(this@FloatingAssistantService, 8f), 0, UiKit.dp(this@FloatingAssistantService, 8f))
        }
        scroll.addView(transcript, ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        messageScroll = scroll
        messagesView = transcript

        val statusLine = UiKit.text(this, status, 11f, p.muted)
        statusLine.setPadding(UiKit.dp(this, 2f), UiKit.dp(this, 4f), UiKit.dp(this, 2f), UiKit.dp(this, 6f))
        root.addView(statusLine)
        statusView = statusLine

        val conf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        root.addView(conf)
        confirmationBox = conf

        val compose = UiKit.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val edit = UiKit.input(this, UiStrings.text(this, "message_hint")).apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 2
            setSingleLine(false)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { sendInput(); true } else false
            }
        }
        input = edit
        compose.addView(edit, LinearLayout.LayoutParams(0, UiKit.dp(this, 48f), 1f))
        compose.addView(smallControl("🎙", UiStrings.text(this, "listen")) { startVoice() })
        compose.addView(UiKit.button(this, UiStrings.text(this, "send"), primary = true, compact = true) { sendInput() })
        root.addView(UiKit.space(this, 7))
        root.addView(compose)

        val display = resources.displayMetrics
        val width = minOf(display.widthPixels - UiKit.dp(this, 24f), UiKit.dp(this, 380f)).coerceAtLeast(UiKit.dp(this, 280f))
        val height = minOf(display.heightPixels - UiKit.dp(this, 80f), UiKit.dp(this, 540f)).coerceAtLeast(UiKit.dp(this, 360f))
        val params = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = UiKit.dp(this@FloatingAssistantService, 50f)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        }
        try {
            windowManager.addView(root, params)
            panel = root
            refreshTranscript()
        } catch (_: Exception) {
            panel = null
            showBubble()
        }
    }

    private fun smallControl(glyph: String, description: String, click: () -> Unit): TextView =
        UiKit.text(this, glyph, 19f, UiKit.palette(this).text, true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            setPadding(UiKit.dp(this@FloatingAssistantService, 10f), UiKit.dp(this@FloatingAssistantService, 7f), UiKit.dp(this@FloatingAssistantService, 10f), UiKit.dp(this@FloatingAssistantService, 7f))
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    private fun runQuickAction(name: String, args: JSONObject = JSONObject()) {
        val validated = ToolCatalog.validate(name, args.toString()) ?: return
        val result = phoneActions.execute(validated)
        runCatching { app.database.recordAction(conversationId, name, validated.summary, result) }
        status = result
        updateStatus()
    }

    private fun tOverlay(key: String): String = UiStrings.text(this, key)

    private fun sendInput() {
        val text = input?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        input?.setText("")
        preview = ""
        status = UiStrings.text(this, "thinking")
        refreshTranscript()
        val accepted = app.agent.sendMessage(conversationId, text, object : AgentEngine.Listener {
            override fun onStarted() { status = UiStrings.text(this@FloatingAssistantService, "thinking"); refreshTranscript() }
            override fun onDelta(text: String) { preview += text; refreshTranscript(scroll = true) }
            override fun onStreamReset() { preview = ""; refreshTranscript() }
            override fun onStatus(text: String) { status = text; updateStatus() }
            override fun onConfirmation(summary: String, answer: (Boolean) -> Unit) {
                if (panel == null) { answer(false); return }
                pendingConfirmation = answer
                showConfirmation(summary)
            }
            override fun onComplete() {
                preview = ""; status = ""; hideConfirmation(); refreshTranscript(scroll = true)
                if (app.settings.speakResponses) app.database.messages(conversationId, 1).lastOrNull()?.let {
                    if (it.role == "assistant") app.voiceOutput.speak(it.content, app.settings.language)
                }
            }
            override fun onError(message: String) { preview = ""; status = message; refreshTranscript(scroll = true) }
            override fun onCancelled() { preview = ""; status = UiStrings.text(this@FloatingAssistantService, "stop"); refreshTranscript() }
        })
        if (!accepted && !app.agent.isBusy()) {
            // Engine reports configuration errors asynchronously; keep the existing composer available.
        }
    }

    private fun showConfirmation(summary: String) {
        val box = confirmationBox ?: run { resolveConfirmation(false); return }
        box.removeAllViews()
        val p = UiKit.palette(this)
        box.setPadding(UiKit.dp(this, 10f), UiKit.dp(this, 8f), UiKit.dp(this, 10f), UiKit.dp(this, 8f))
        box.background = rounded(p.accentSoft, UiKit.dp(this, 14f), p.accent, UiKit.dp(this, 1f))
        box.addView(UiKit.text(this, UiStrings.text(this, "confirm_action") + "\n$summary", 12f, p.text, true))
        val row = UiKit.row(this)
        row.addView(UiKit.button(this, UiStrings.text(this, "allow"), primary = true, compact = true) {
            resolveConfirmation(true)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(UiKit.button(this, UiStrings.text(this, "deny"), compact = true) {
            resolveConfirmation(false)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(UiKit.space(this, 5))
        box.addView(row)
        box.visibility = View.VISIBLE
    }

    private fun hideConfirmation() {
        confirmationBox?.visibility = View.GONE
        confirmationBox?.removeAllViews()
    }

    private fun resolveConfirmation(accepted: Boolean) {
        val callback = pendingConfirmation
        pendingConfirmation = null
        hideConfirmation()
        callback?.invoke(accepted)
    }

    private fun refreshTranscript(scroll: Boolean = false) {
        val transcript = messagesView ?: return
        val p = UiKit.palette(this)
        transcript.removeAllViews()
        val entries = runCatching { app.database.messages(conversationId, 50) }.getOrDefault(emptyList())
        entries.forEach { addMessageBubble(transcript, it, p) }
        if (preview.isNotEmpty()) addPreviewBubble(transcript, preview, p)
        if (entries.isEmpty() && preview.isBlank()) {
            transcript.addView(UiKit.text(this, UiStrings.text(this, "empty_chat"), 13f, p.muted).apply {
                setPadding(UiKit.dp(this@FloatingAssistantService, 6f), UiKit.dp(this@FloatingAssistantService, 10f), UiKit.dp(this@FloatingAssistantService, 6f), UiKit.dp(this@FloatingAssistantService, 8f))
            })
        }
        updateStatus()
        if (scroll) messageScroll?.post { messageScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addMessageBubble(container: LinearLayout, message: ChatMessage, p: com.myaiphone.app.ui.Palette) {
        if (message.role == "tool") return
        val user = message.role == "user"
        val bubble = UiKit.text(this, message.content, 13f, p.text).apply {
            setPadding(UiKit.dp(this@FloatingAssistantService, 11f), UiKit.dp(this@FloatingAssistantService, 8f), UiKit.dp(this@FloatingAssistantService, 11f), UiKit.dp(this@FloatingAssistantService, 8f))
            background = rounded(if (user) p.userBubble else p.raised, UiKit.dp(this@FloatingAssistantService, 15f))
            setTextIsSelectable(true)
        }
        val row = UiKit.row(this, if (user) Gravity.END else Gravity.START)
        row.addView(bubble, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.70f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(row)
        container.addView(UiKit.space(this, 6))
    }

    private fun addPreviewBubble(container: LinearLayout, text: String, p: com.myaiphone.app.ui.Palette) {
        val previewView = UiKit.text(this, text, 13f, p.text).apply {
            setPadding(UiKit.dp(this@FloatingAssistantService, 11f), UiKit.dp(this@FloatingAssistantService, 8f), UiKit.dp(this@FloatingAssistantService, 11f), UiKit.dp(this@FloatingAssistantService, 8f))
            background = rounded(p.raised, UiKit.dp(this@FloatingAssistantService, 15f))
        }
        container.addView(previewView, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.70f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun updateStatus() { statusView?.text = status; statusView?.visibility = if (status.isBlank()) View.GONE else View.VISIBLE }

    private fun startVoice() {
        val controller = voiceController ?: return
        controller.start(
            onListening = { status = UiStrings.text(this, "listening"); updateStatus() },
            onPartial = { status = it; updateStatus() },
            onFinal = { recognized -> input?.setText(recognized); status = ""; updateStatus() },
            onError = { error ->
                status = if (error.contains("permission", true)) UiStrings.text(this, "microphone_permission") else error
                updateStatus()
                if (error.contains("permission", true)) openMain()
            }
        )
    }

    private fun openMain() {
        if (panel != null) minimizePanel()
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
    }

    private fun minimizePanel() {
        if (pendingConfirmation != null) resolveConfirmation(false)
        hideKeyboard()
        removePanel()
        showBubble()
    }

    private fun hideKeyboard() {
        input?.let { view ->
            try { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0) } catch (_: Exception) { }
        }
    }

    private fun removeBubble() {
        bubble?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        bubble = null
    }

    private fun removePanel() {
        panel?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        panel = null
        messagesView = null
        messageScroll = null
        statusView = null
        confirmationBox = null
        input = null
    }

    private fun rounded(color: Int, radius: Int, strokeColor: Int? = null, strokeWidth: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
        if (strokeColor != null && strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }

    private fun makeNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Floating assistant", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Visible notification while the floating assistant is running."
            })
        }
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPending = PendingIntent.getActivity(this, 1, openIntent, pendingFlags())
        val stopIntent = Intent(this, FloatingAssistantService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 2, stopIntent, pendingFlags())
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("MY AI PHONE is active")
            .setContentText("Floating assistant running · tap Stop to close")
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending).build())
            .build()
    }

    private fun pendingFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

    private fun stopAssistant() {
        app.agent.cancel()
        pendingConfirmation = null
        app.settings.overlayWasEnabled = false
        voiceController?.stop()
        removePanel(); removeBubble()
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        voiceController?.stop()
        pendingConfirmation = null
        removePanel(); removeBubble()
        app.settings.overlayWasEnabled = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.myaiphone.app.overlay.START"
        const val ACTION_STOP = "com.myaiphone.app.overlay.STOP"
        private const val CHANNEL_ID = "my_ai_phone_overlay"
        private const val NOTIFICATION_ID = 2601
    }
}
