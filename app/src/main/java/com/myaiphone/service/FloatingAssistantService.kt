package com.myaiphone.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.myaiphone.MyAiPhoneApp
import com.myaiphone.R
import com.myaiphone.agent.ChatUiState
import com.myaiphone.core.AppLanguage
import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.databinding.FloatingBubbleBinding
import com.myaiphone.databinding.FloatingPanelBinding
import com.myaiphone.phone.Permissions
import com.myaiphone.ui.main.MainActivity
import com.myaiphone.voice.SpeechFailure
import com.myaiphone.voice.SpeechInput
import com.myaiphone.voice.SpeechOutput
import io.noties.markwon.Markwon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/**
 * The floating assistant: a draggable bubble above other apps that expands into a
 * compact chat panel with voice input, text input, confirmations and a way back into
 * the full app. Runs only while the user keeps it on.
 */
class FloatingAssistantService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var bubbleBinding: FloatingBubbleBinding? = null
    private var panelBinding: FloatingPanelBinding? = null

    private lateinit var speechInput: SpeechInput
    private lateinit var speechOutput: SpeechOutput
    private val markwon by lazy { Markwon.create(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var lastSpokenId: String? = null
    private var listening = false

    private val controller get() = ServiceLocator.assistant

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        speechInput = SpeechInput(this)
        speechOutput = SpeechOutput(this)
        startForegroundCompat()
        addBubble()
        observeState()
        setupSpeech()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setFloatingDesired(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Permissions.canDrawOverlays(this)) {
            Log.w("Overlay permission revoked; stopping floating assistant")
            Prefs.setFloatingDesired(false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        stateJob?.cancel()
        scope.cancel()
        speechInput.destroy()
        speechOutput.shutdown()
        removePanel()
        removeBubble()
        super.onDestroy()
    }

    // ---- notification / lifecycle ----

    private fun startForegroundCompat() {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingAssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, MyAiPhoneApp.CHANNEL_FLOATING)
            .setSmallIcon(R.drawable.ic_sparkle_mono)
            .setContentTitle(getString(R.string.notification_floating_title))
            .setContentText(getString(R.string.notification_floating_body))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    // ---- bubble ----

    private fun themedInflater(): LayoutInflater =
        LayoutInflater.from(ContextThemeWrapper(this, R.style.Theme_MyAiPhone))

    private fun addBubble() {
        if (bubbleView != null) return
        val binding = FloatingBubbleBinding.inflate(themedInflater())
        bubbleBinding = binding
        val params = overlayParams(
            width = dp(60),
            height = dp(60),
            focusable = false
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val savedX = Prefs.bubbleX()
            val savedY = Prefs.bubbleY()
            x = if (savedX >= 0) savedX else dp(8)
            y = if (savedY >= 0) savedY else screenHeight() / 3
        }
        attachDrag(binding.root, params, onTap = { showPanel() })
        runCatching { windowManager.addView(binding.root, params) }
            .onFailure { Log.w("Could not add floating bubble", it) }
        bubbleView = binding.root
    }

    private fun removeBubble() {
        bubbleView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        bubbleView = null
        bubbleBinding = null
    }

    private fun attachDrag(view: View, params: WindowManager.LayoutParams, onTap: () -> Unit) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    params.x = (initialX + dx).toInt().coerceIn(0, screenWidth() - dp(60))
                    params.y = (initialY + dy).toInt().coerceIn(0, screenHeight() - dp(60))
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        Prefs.saveBubblePosition(params.x, params.y)
                    } else {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ---- panel ----

    private fun showPanel() {
        if (panelView != null) return
        removeBubble()
        val binding = FloatingPanelBinding.inflate(themedInflater())
        panelBinding = binding

        val width = min(screenWidth() - dp(24), dp(380))
        val params = overlayParams(width = width, height = WindowManager.LayoutParams.WRAP_CONTENT, focusable = true).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Prefs.bubbleX().takeIf { it >= 0 }?.coerceAtMost(screenWidth() - width) ?: dp(12)
            y = Prefs.bubbleY().takeIf { it >= 0 }?.coerceAtMost(screenHeight() / 2) ?: (screenHeight() / 5)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        // Header drag moves the whole panel.
        attachDrag(binding.panelRoot, params, onTap = {})

        binding.panelMinimize.setOnClickListener { hidePanel() }
        binding.panelOpenApp.setOnClickListener { openFullApp() }
        binding.panelClose.setOnClickListener {
            Prefs.setFloatingDesired(false)
            stopSelf()
        }
        binding.panelSend.setOnClickListener { sendFromPanel() }
        binding.panelInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendFromPanel()
                true
            } else false
        }
        binding.panelMic.setOnClickListener { toggleListening() }
        binding.panelConfirmAllow.setOnClickListener { controller.respondToConfirmation(true) }
        binding.panelConfirmDeny.setOnClickListener { controller.respondToConfirmation(false) }

        runCatching { windowManager.addView(binding.panelRoot, params) }
            .onFailure { Log.w("Could not add floating panel", it) }
        panelView = binding.panelRoot
        render(controller.state.value)
    }

    private fun hidePanel() {
        removePanel()
        addBubble()
    }

    private fun removePanel() {
        panelView?.let { view -> runCatching { windowManager.removeView(view) } }
        panelView = null
        panelBinding = null
    }

    private fun openFullApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
        hidePanel()
    }

    // ---- chat wiring ----

    private fun observeState() {
        stateJob?.cancel()
        stateJob = scope.launch {
            var previous: ChatUiState? = null
            controller.state.collect { state ->
                render(state)
                if (previous?.isBusy == true && !state.isBusy) maybeSpeak(state)
                previous = state
            }
        }
    }

    private fun render(state: ChatUiState) {
        val binding = panelBinding ?: return
        binding.panelStatus.text = state.statusText
            ?: if (state.isBusy) getString(R.string.processing) else state.provider.label

        binding.panelConfirm.visibility = if (state.confirmation != null) View.VISIBLE else View.GONE
        state.confirmation?.let { binding.panelConfirmText.text = it.summary }

        val container = binding.panelMessages
        container.removeAllViews()
        val recent = state.messages.takeLast(6)
        if (recent.isEmpty() && state.streamingText.isBlank()) {
            container.addView(messageView(getString(R.string.empty_chat_title), isUser = false, muted = true))
        }
        recent.forEach { message ->
            container.addView(messageView(message.text, message.role == "USER"))
        }
        if (state.isBusy) {
            container.addView(
                messageView(
                    state.streamingText.ifBlank { getString(R.string.thinking) },
                    isUser = false,
                    muted = state.streamingText.isBlank()
                )
            )
        }
        if (state.error != null) {
            container.addView(messageView(state.error.message, isUser = false, muted = true, error = true))
        }
        binding.panelScroll.post { binding.panelScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun messageView(text: String, isUser: Boolean, muted: Boolean = false, error: Boolean = false): TextView {
        val context = panelBinding?.root?.context ?: ContextThemeWrapper(this, R.style.Theme_MyAiPhone)
        val view = TextView(context).apply {
            val body = text.take(1200)
            if (isUser || muted) setText(body) else markwon.setMarkdown(this, body)
            textSize = 12.5f
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (isUser) R.color.white else if (error) R.color.brand_red else R.color.dark_text
                )
            )
            setBackgroundResource(if (isUser) R.drawable.bg_user_bubble else R.drawable.bg_assistant_bubble)
            val pad = dp(10)
            setPadding(pad, dp(8), pad, dp(8))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                gravity = if (isUser) Gravity.END else Gravity.START
            }
            layoutParams = lp
            maxWidth = (screenWidth() * 0.72).toInt()
        }
        return view
    }

    private fun sendFromPanel() {
        val binding = panelBinding ?: return
        val text = binding.panelInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        binding.panelInput.setText("")
        if (Prefs.modelId() == null && !Prefs.autoFreeModel()) {
            binding.panelStatus.text = getString(R.string.choose_model)
            openFullApp()
            return
        }
        controller.send(text)
    }

    private fun maybeSpeak(state: ChatUiState) {
        if (!Prefs.ttsEnabled()) return
        val last = state.messages.lastOrNull { it.role == "ASSISTANT" } ?: return
        if (last.id == lastSpokenId) return
        lastSpokenId = last.id
        val language = if (Prefs.appLanguage() == AppLanguage.AMHARIC) "am" else null
        speechOutput.speak(last.text, language)
    }

    // ---- speech ----

    private fun setupSpeech() {
        speechInput.onListeningChanged = { isListening ->
            listening = isListening
            panelBinding?.panelMic?.setBackgroundResource(
                if (isListening) R.drawable.bg_bubble_floating else R.drawable.bg_input
            )
            if (isListening) panelBinding?.panelStatus?.text = getString(R.string.listening)
        }
        speechInput.onResult = { text ->
            listening = false
            val binding = panelBinding
            if (binding != null) {
                if (Prefs.voicePreview()) {
                    binding.panelInput.setText(text)
                    binding.panelInput.setSelection(text.length)
                    binding.panelStatus.text = getString(R.string.voice_preview_title)
                } else {
                    binding.panelInput.setText("")
                    controller.send(text)
                }
            }
        }
        speechInput.onFailure = { failure, _ ->
            listening = false
            panelBinding?.panelMic?.setBackgroundResource(R.drawable.bg_input)
            panelBinding?.panelStatus?.text = when (failure) {
                SpeechFailure.UNAVAILABLE -> getString(R.string.speech_unavailable)
                SpeechFailure.LANGUAGE_UNSUPPORTED -> getString(R.string.speech_not_supported_lang)
                SpeechFailure.PERMISSION -> getString(R.string.mic_permission_needed)
                SpeechFailure.NETWORK -> getString(R.string.error_network)
                SpeechFailure.NO_MATCH -> getString(R.string.speech_error, "")
                else -> getString(R.string.error_generic)
            }
        }
    }

    private fun toggleListening() {
        if (listening) {
            speechInput.stop()
            return
        }
        if (!Permissions.hasMic(this)) {
            panelBinding?.panelStatus?.text = getString(R.string.mic_permission_needed)
            openFullApp()
            return
        }
        speechInput.start(Prefs.voiceLanguage())
    }

    // ---- helpers ----

    private fun overlayParams(width: Int, height: Int, focusable: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return WindowManager.LayoutParams(width, height, type, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    private fun screenWidth(): Int = resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = resources.displayMetrics.heightPixels
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_STOP = "com.myaiphone.action.STOP_FLOATING"
        private const val NOTIFICATION_ID = 4211

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, FloatingAssistantService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingAssistantService::class.java))
        }
    }
}
