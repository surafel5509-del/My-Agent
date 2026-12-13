package com.myaiphone.app.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.myaiphone.app.MyAiPhoneApp
import com.myaiphone.app.R
import com.myaiphone.app.accessibility.AiAccessibilityService
import com.myaiphone.app.agent.AgentEngine
import com.myaiphone.app.ai.AiProvider
import com.myaiphone.app.ai.ModelInfo
import com.myaiphone.app.ai.SelectedModel
import com.myaiphone.app.data.ChatMessage
import com.myaiphone.app.data.Conversation
import com.myaiphone.app.overlay.FloatingAssistantService
import com.myaiphone.app.voice.VoiceController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Single-activity Android 8-compatible native UI; no AndroidX or remote UI services required. */
class MainActivity : Activity() {
    private val app: MyAiPhoneApp get() = application as MyAiPhoneApp
    private var currentTab = TAB_CHAT
    private var conversationId = -1L
    private var rootLayout: LinearLayout? = null
    private var chatMessages: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var chatStatusView: TextView? = null
    private var chatRetryButton: TextView? = null
    private var chatInput: EditText? = null
    private var chatSendButton: TextView? = null
    private var streamPreview = ""
    private var chatStatus = ""
    private var lastRequestFailed = false
    private var historyList: LinearLayout? = null
    private var modelResults: LinearLayout? = null
    private var historyQuery = ""
    private var modelSearchQuery = ""
    private var modelFreeOnly = false
    private var modelCatalogProvider = AiProvider.OPENROUTER
    private var modelCatalog: List<ModelInfo> = emptyList()
    private var modelCatalogLoaded = false
    private var modelFetchAttempted = false
    private var modelLoading = false
    private var modelError = ""
    private var voiceController: VoiceController? = null
    private var waitingForMicPermission = false
    private var lastVoiceInput: EditText? = null
    private var voiceListening = false
    private var statusAnimator: ObjectAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val savedTheme = getSharedPreferences("my_ai_phone_preferences", Context.MODE_PRIVATE).getString("theme", "system") ?: "system"
        val systemDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        setTheme(if (savedTheme == "dark" || (savedTheme == "system" && systemDark)) R.style.Theme_MyAiPhone_Dark else R.style.Theme_MyAiPhone_Light)
        super.onCreate(savedInstanceState)
        voiceController = VoiceController(this, app.settings)
        conversationId = app.database.ensureConversation(app.settings.currentConversationId)
        app.settings.currentConversationId = conversationId
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && rootLayout != null) {
            if (currentTab == TAB_PHONE) render()
            if (currentTab == TAB_CHAT) refreshChatTranscript(scrollToBottom = false)
        }
    }

    override fun onDestroy() {
        voiceController?.stop()
        statusAnimator?.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentTab != TAB_CHAT) {
            currentTab = TAB_CHAT
            render()
        } else super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && waitingForMicPermission) {
                waitingForMicPermission = false
                startVoice(lastVoiceInput)
            } else {
                waitingForMicPermission = false
                setChatStatus(t("microphone_permission"), error = true)
            }
        } else if (requestCode == REQUEST_CAMERA) {
            toast(if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) t("permission_granted") else t("permission_required"))
            if (currentTab == TAB_PHONE) render()
        }
    }

    private fun render() {
        if (currentTab != TAB_CHAT) { statusAnimator?.cancel(); statusAnimator = null }
        val p = UiKit.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.background)
        }
        rootLayout = root
        root.addView(buildHeader())
        val body = when (currentTab) {
            TAB_CHAT -> buildChatScreen()
            TAB_HISTORY -> buildHistoryScreen()
            TAB_MODELS -> buildModelsScreen()
            TAB_PHONE -> buildPhoneScreen()
            else -> buildSettingsScreen()
        }
        body.alpha = 0f
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(buildBottomNavigation())
        setContentView(root)
        body.animate().alpha(1f).setDuration(160L).start()
        window.statusBarColor = p.background
        window.navigationBarColor = p.background
        if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = if (app.settings.theme == "light" || (app.settings.theme == "system" && !isSystemDark()))
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        }
        if (currentTab == TAB_MODELS) maybeAutoLoadModels()
    }

    private fun buildHeader(): View {
        val p = UiKit.palette(this)
        val row = UiKit.row(this).apply {
            setPadding(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 8f))
        }
        val logo = UiKit.text(this, "✦", 20f, Color.parseColor("#06251D"), true).apply {
            gravity = Gravity.CENTER
            background = UiKit.rounded(p.accent, UiKit.dp(this@MainActivity, 16f))
        }
        row.addView(logo, LinearLayout.LayoutParams(UiKit.dp(this, 42f), UiKit.dp(this, 42f)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        titleBox.addView(UiKit.text(this, "MY AI PHONE", 17f, p.text, true))
        titleBox.addView(UiKit.text(this, t("tagline"), 10.5f, p.muted))
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = UiKit.dp(this@MainActivity, 11f) }
        row.addView(titleBox, lp)
        row.addView(UiKit.button(this, "＋", primary = true, compact = true) { createNewConversation() }.apply { contentDescription = t("new_chat") })
        return row
    }

    private fun buildBottomNavigation(): View {
        val p = UiKit.palette(this)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = UiKit.rounded(p.surface, UiKit.dp(this@MainActivity, 18f), p.border, UiKit.dp(this@MainActivity, 1f))
            setPadding(UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 4f), UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 4f))
        }
        val items = listOf(
            Triple(TAB_CHAT, "✦", "chat"), Triple(TAB_HISTORY, "◷", "history"), Triple(TAB_MODELS, "▦", "models"),
            Triple(TAB_PHONE, "⌘", "phone"), Triple(TAB_SETTINGS, "⚙", "settings")
        )
        items.forEach { (tab, icon, key) ->
            val selected = currentTab == tab
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(0, UiKit.dp(this@MainActivity, 4f), 0, UiKit.dp(this@MainActivity, 4f))
                background = if (selected) UiKit.rounded(p.accentSoft, UiKit.dp(this@MainActivity, 13f)) else null
                setOnClickListener {
                    currentTab = tab
                    if (tab == TAB_MODELS) prepareModelCatalog(app.settings.provider)
                    render()
                }
            }
            cell.addView(UiKit.text(this, icon, 18f, if (selected) p.accent else p.muted, true))
            cell.addView(UiKit.text(this, t(key), 10f, if (selected) p.accent else p.muted, selected))
            bar.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        return LinearLayout(this).apply {
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@MainActivity, 58f)))
        }
    }

    private fun buildChatScreen(): View {
        statusAnimator?.cancel()
        statusAnimator = null
        val p = UiKit.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 16f), UiKit.dp(this@MainActivity, 4f), UiKit.dp(this@MainActivity, 16f), UiKit.dp(this@MainActivity, 5f))
        }
        val providerRow = UiKit.row(this)
        providerRow.addView(UiKit.text(this, t("default_provider"), 12f, p.muted, true))
        val spinner = providerSpinner { provider ->
            if (provider != app.settings.provider) {
                app.settings.provider = provider
                refreshChatHeaderModel()
            }
        }
        providerRow.addView(spinner, LinearLayout.LayoutParams(0, UiKit.dp(this, 42f), 1f))
        root.addView(providerRow)

        val modelRow = UiKit.row(this)
        val selected = app.settings.selectedModel()
        val modelTitle = selected?.let { "${it.name} · ${it.id}" } ?: t("choose_model")
        val modelButton = UiKit.button(this, modelTitle, compact = true) {
            currentTab = TAB_MODELS
            prepareModelCatalog(app.settings.provider)
            render()
        }
        modelRow.addView(modelButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(UiKit.button(this, t("free_models"), primary = true, compact = true) { openFreeModels() })
        modelRow.addView(UiKit.button(this, t("memory"), compact = true) { editConversationMemory() })
        root.addView(modelRow)
        root.addView(UiKit.space(this, 5))
        val providerInfo = UiKit.text(this, t("text_sent"), 10.5f, p.muted)
        providerInfo.setPadding(UiKit.dp(this, 2f), 0, UiKit.dp(this, 2f), UiKit.dp(this, 4f))
        root.addView(providerInfo)
        root.addView(UiKit.text(this, t("memory_note"), 9.5f, p.muted).apply { setPadding(UiKit.dp(this@MainActivity, 2f), 0, 0, UiKit.dp(this@MainActivity, 3f)) })

        val scroll = ScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val messages = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, UiKit.dp(this@MainActivity, 5f), 0, UiKit.dp(this@MainActivity, 6f)) }
        scroll.addView(messages, ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        chatMessages = messages
        chatScroll = scroll

        val statusRow = UiKit.row(this)
        val status = UiKit.text(this, chatStatus, 11.5f, if (lastRequestFailed) p.danger else p.muted)
        status.maxLines = 3
        statusRow.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        chatStatusView = status
        val retry = UiKit.button(this, t("retry"), compact = true) { retryLastMessage() }
        chatRetryButton = retry
        statusRow.addView(retry)
        root.addView(statusRow)

        val composer = UiKit.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 5f))
            background = UiKit.rounded(p.surface, UiKit.dp(this@MainActivity, 16f), p.border, UiKit.dp(this@MainActivity, 1f))
        }
        val mic = UiKit.button(this, "🎙", compact = true) { startVoice(chatInput) }.apply { contentDescription = t("listen") }
        composer.addView(mic)
        val input = UiKit.input(this, t("message_hint"), multiline = true).apply {
            minLines = 1
            maxLines = 4
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 7f))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { sendOrStop(); true } else false
            }
        }
        chatInput = input
        composer.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val send = UiKit.button(this, if (app.agent.isBusy()) t("stop") else t("send"), primary = !app.agent.isBusy(), compact = true) { sendOrStop() }
        chatSendButton = send
        composer.addView(send)
        root.addView(UiKit.space(this, 5))
        root.addView(composer)

        refreshChatTranscript(scrollToBottom = false)
        updateChatStatus()
        return root
    }

    private fun refreshChatHeaderModel() {
        // The compact screen is rebuilt to reflect the model saved for the selected provider.
        render()
    }

    private fun editConversationMemory() {
        val p = UiKit.palette(this)
        val edit = UiKit.input(this, t("memory_hint"), multiline = true).apply {
            setText(app.database.memory(conversationId).orEmpty())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(t("memory"))
            .setMessage(t("memory_note"))
            .setView(edit)
            .setPositiveButton(t("save_memory"), null)
            .setNeutralButton(t("delete"), null)
            .setNegativeButton(t("cancel"), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(p.accent)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = edit.text.toString().trim()
                if (value.isBlank()) app.database.clearMemory(conversationId) else app.database.saveMemory(conversationId, value)
                dialog.dismiss()
                toast(t("saved"))
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                app.database.clearMemory(conversationId)
                dialog.dismiss()
                toast(t("deleted"))
            }
        }
        dialog.show()
    }

    private fun refreshChatTranscript(scrollToBottom: Boolean) {
        val container = chatMessages ?: return
        val p = UiKit.palette(this)
        container.removeAllViews()
        val messages = runCatching { app.database.messages(conversationId, 80) }.getOrDefault(emptyList())
        if (messages.none { it.role == "user" || it.role == "assistant" }) {
            val welcome = UiKit.card(this, 18)
            welcome.addView(UiKit.text(this, "MY AI PHONE", 19f, p.text, true))
            welcome.addView(UiKit.space(this, 5))
            welcome.addView(UiKit.text(this, t("empty_chat"), 13f, p.muted))
            container.addView(welcome)
        } else {
            messages.forEach { message -> if (message.role != "tool" && message.content.isNotBlank()) addChatMessage(container, message, p) }
        }
        if (streamPreview.isNotEmpty()) addStreamingMessage(container, streamPreview, p)
        else if (app.agent.isBusy()) {
            container.addView(UiKit.text(this, t("thinking"), 12f, p.muted).apply { setPadding(UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 7f), 0, UiKit.dp(this@MainActivity, 7f)) })
        }
        updateChatStatus()
        if (scrollToBottom) chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addChatMessage(container: LinearLayout, message: ChatMessage, p: Palette) {
        val user = message.role == "user"
        val alignment = if (user) Gravity.END else Gravity.START
        val row = UiKit.row(this, alignment)
        val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = if (user) Gravity.END else Gravity.START }
        val text = UiKit.text(this, "", 14f, p.text).apply {
            this.text = MarkdownRenderer.render(message.content, p)
            setTextIsSelectable(true)
            setPadding(UiKit.dp(this@MainActivity, 13f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 13f), UiKit.dp(this@MainActivity, 10f))
            background = UiKit.rounded(if (user) p.userBubble else p.surface, UiKit.dp(this@MainActivity, 17f), if (user) null else p.border, if (user) 0 else UiKit.dp(this@MainActivity, 1f))
            setOnLongClickListener { copyText(message.content); true }
        }
        val maxWidth = (resources.displayMetrics.widthPixels - UiKit.dp(this, 78f)).coerceAtLeast(UiKit.dp(this, 160f))
        wrapper.addView(text, LinearLayout.LayoutParams(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (!user) {
            val copy = UiKit.text(this, "⧉  ${t("copy")}", 10.5f, p.muted, true).apply {
                gravity = Gravity.END
                setPadding(UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 4f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 4f))
                isClickable = true
                setOnClickListener { copyText(message.content) }
            }
            wrapper.addView(copy)
        }
        row.addView(wrapper)
        container.addView(row)
        container.addView(UiKit.space(this, 7))
    }

    private fun addStreamingMessage(container: LinearLayout, content: String, p: Palette) {
        val row = UiKit.row(this, Gravity.START)
        val text = UiKit.text(this, "", 14f, p.text).apply {
            this.text = MarkdownRenderer.render(content, p)
            setPadding(UiKit.dp(this@MainActivity, 13f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 13f), UiKit.dp(this@MainActivity, 10f))
            background = UiKit.rounded(p.surface, UiKit.dp(this@MainActivity, 17f), p.border, UiKit.dp(this@MainActivity, 1f))
        }
        row.addView(text, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels - UiKit.dp(this, 78f)).coerceAtLeast(UiKit.dp(this, 160f)), ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(row)
    }

    private fun updateChatStatus() {
        chatStatusView?.text = chatStatus
        chatStatusView?.setTextColor(if (lastRequestFailed) UiKit.palette(this).danger else UiKit.palette(this).muted)
        chatStatusView?.visibility = if (chatStatus.isBlank()) View.GONE else View.VISIBLE
        chatRetryButton?.visibility = if (lastRequestFailed) View.VISIBLE else View.GONE
        chatSendButton?.text = if (app.agent.isBusy()) t("stop") else t("send")
        chatSendButton?.background = UiKit.rounded(if (app.agent.isBusy()) UiKit.palette(this).raised else UiKit.palette(this).accent, UiKit.dp(this, 14f))
        chatSendButton?.setTextColor(if (app.agent.isBusy()) UiKit.palette(this).text else Color.parseColor("#06251D"))
        if (app.agent.isBusy() || voiceListening) {
            if (chatStatusView != null && statusAnimator?.isStarted != true) {
                statusAnimator = ObjectAnimator.ofFloat(chatStatusView, View.ALPHA, 0.45f, 1f).apply {
                    duration = 520L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            statusAnimator?.cancel()
            statusAnimator = null
            chatStatusView?.alpha = 1f
        }
    }

    private fun setChatStatus(message: String, error: Boolean = false) {
        chatStatus = message
        lastRequestFailed = error
        updateChatStatus()
    }

    private fun sendOrStop() {
        if (app.agent.isBusy()) {
            app.agent.cancel()
            chatStatus = t("stop")
            lastRequestFailed = false
            updateChatStatus()
            return
        }
        val text = chatInput?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        lastRequestFailed = false
        streamPreview = ""
        chatStatus = t("thinking")
        val accepted = app.agent.sendMessage(conversationId, text, agentListener())
        if (accepted) {
            chatInput?.setText("")
            refreshChatTranscript(scrollToBottom = true)
        }
    }

    private fun retryLastMessage() {
        if (app.agent.isBusy()) return
        streamPreview = ""
        lastRequestFailed = false
        chatStatus = t("thinking")
        if (app.agent.retryLast(conversationId, agentListener())) refreshChatTranscript(scrollToBottom = true)
    }

    private fun agentListener(): AgentEngine.Listener = object : AgentEngine.Listener {
        override fun onStarted() {
            lastRequestFailed = false
            chatStatus = t("thinking")
            refreshChatTranscript(scrollToBottom = true)
        }
        override fun onDelta(text: String) {
            streamPreview += text
            refreshChatTranscript(scrollToBottom = true)
        }
        override fun onStreamReset() {
            streamPreview = ""
            refreshChatTranscript(scrollToBottom = true)
        }
        override fun onStatus(text: String) {
            chatStatus = text
            lastRequestFailed = false
            updateChatStatus()
        }
        override fun onConfirmation(summary: String, answer: (Boolean) -> Unit) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle(t("confirm_action"))
                .setMessage("$summary\n\n${t("action_confirm_note")}")
                .setPositiveButton(t("allow")) { _, _ -> answer(true) }
                .setNegativeButton(t("deny")) { _, _ -> answer(false) }
                .setOnCancelListener { answer(false) }
                .show()
        }
        override fun onComplete() {
            streamPreview = ""
            chatStatus = ""
            lastRequestFailed = false
            refreshChatTranscript(scrollToBottom = true)
            if (app.settings.speakResponses) {
                app.database.messages(conversationId, 1).lastOrNull()?.takeIf { it.role == "assistant" }?.let {
                    app.voiceOutput.speak(it.content, app.settings.language)
                }
            }
        }
        override fun onError(message: String) {
            streamPreview = ""
            chatStatus = message
            lastRequestFailed = true
            refreshChatTranscript(scrollToBottom = false)
        }
        override fun onCancelled() {
            streamPreview = ""
            chatStatus = t("stop")
            lastRequestFailed = false
            refreshChatTranscript(scrollToBottom = true)
        }
    }

    private fun startVoice(target: EditText?) {
        lastVoiceInput = target
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            waitingForMicPermission = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            return
        }
        val controller = voiceController ?: return
        if (!controller.isAvailable()) {
            setChatStatus(t("voice_unavailable"), error = true)
            return
        }
        controller.start(
            onListening = { voiceListening = true; setChatStatus(t("listening")) },
            onPartial = { partial -> setChatStatus(partial) },
            onFinal = { recognized ->
                voiceListening = false
                target?.setText(recognized)
                target?.setSelection(target.text.length)
                setChatStatus("")
            },
            onError = { message -> voiceListening = false; setChatStatus(message, error = true) }
        )
    }

    private fun buildHistoryScreen(): View {
        val p = UiKit.palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f))
        }
        content.addView(UiKit.section(this, t("history")))
        val search = UiKit.input(this, t("search_history")).apply { setText(historyQuery) }
        content.addView(search)
        content.addView(UiKit.space(this, 8))
        val controls = UiKit.row(this)
        controls.addView(UiKit.button(this, t("export"), compact = true) { exportConversation(conversationId) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(UiKit.button(this, t("delete_all"), danger = true, compact = true) { confirmDeleteAll() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(controls)
        content.addView(UiKit.space(this, 8))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        historyList = list
        content.addView(list)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { historyQuery = s?.toString().orEmpty(); fillHistoryList() }
            override fun afterTextChanged(s: Editable?) { }
        })
        fillHistoryList()
        return scrollContainer(content)
    }

    private fun fillHistoryList() {
        val list = historyList ?: return
        val p = UiKit.palette(this)
        list.removeAllViews()
        val conversations = runCatching { app.database.conversations(historyQuery) }.getOrDefault(emptyList())
        if (conversations.isEmpty()) {
            list.addView(UiKit.text(this, t("empty_history"), 13f, p.muted).apply { setPadding(0, UiKit.dp(this@MainActivity, 12f), 0, UiKit.dp(this@MainActivity, 12f)) })
            return
        }
        conversations.take(100).forEach { conversation ->
            val card = UiKit.card(this, 14)
            val top = UiKit.row(this)
            val title = UiKit.text(this, conversation.title, 15f, p.text, true)
            top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(UiKit.text(this, displayDate(conversation.updatedAt), 10f, p.muted))
            card.addView(top)
            val last = runCatching { app.database.messages(conversation.id, 1).lastOrNull()?.content.orEmpty() }.getOrDefault("")
            if (last.isNotBlank()) {
                card.addView(UiKit.space(this, 4))
                card.addView(UiKit.text(this, last.take(140), 12f, p.muted))
            }
            card.addView(UiKit.space(this, 8))
            val actions = UiKit.row(this)
            actions.addView(UiKit.button(this, t("rename"), compact = true) { renameConversation(conversation) })
            actions.addView(UiKit.button(this, t("delete"), danger = true, compact = true) { confirmDeleteConversation(conversation) })
            actions.addView(UiKit.button(this, t("chat"), primary = true, compact = true) { openConversation(conversation.id) })
            card.addView(actions)
            list.addView(card)
            list.addView(UiKit.space(this, 8))
        }
    }

    private fun renameConversation(conversation: Conversation) {
        val edit = UiKit.input(this, t("rename")).apply { setText(conversation.title); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle(t("rename")).setView(edit)
            .setPositiveButton(t("save_key")) { _, _ ->
                app.database.renameConversation(conversation.id, edit.text.toString())
                fillHistoryList()
                toast(t("saved"))
            }
            .setNegativeButton(t("cancel"), null).show()
    }

    private fun confirmDeleteConversation(conversation: Conversation) {
        AlertDialog.Builder(this).setTitle(t("delete")).setMessage(t("confirm_delete"))
            .setPositiveButton(t("delete")) { _, _ ->
                app.database.deleteConversation(conversation.id)
                if (conversation.id == conversationId) createNewConversation()
                fillHistoryList()
                toast(t("deleted"))
            }
            .setNegativeButton(t("cancel"), null).show()
    }

    private fun openConversation(id: Long) {
        conversationId = app.database.ensureConversation(id)
        app.settings.currentConversationId = conversationId
        currentTab = TAB_CHAT
        streamPreview = ""
        chatStatus = ""
        render()
    }

    private fun exportConversation(id: Long) {
        val conversation = app.database.conversations().firstOrNull { it.id == id }
        val messages = app.database.messages(id, 1000).filter { it.role == "user" || it.role == "assistant" }
        if (messages.isEmpty()) { toast(t("empty_history")); return }
        AlertDialog.Builder(this)
            .setTitle(t("export"))
            .setMessage(t("export_note"))
            .setPositiveButton(t("export")) { _, _ ->
                val body = buildString {
                    append("MY AI PHONE — ").append(conversation?.title ?: "Conversation").append("\n\n")
                    messages.forEach { message ->
                        append(if (message.role == "user") "You" else "MY AI PHONE")
                            .append(" · ").append(displayDate(message.createdAt)).append("\n")
                            .append(redactSecretsForExport(message.content)).append("\n\n")
                    }
                }
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "MY AI PHONE conversation")
                    putExtra(Intent.EXTRA_TEXT, body)
                }
                startActivity(Intent.createChooser(share, t("export")))
            }
            .setNegativeButton(t("cancel"), null).show()
    }

    private fun createNewConversation() {
        conversationId = app.database.createConversation()
        app.settings.currentConversationId = conversationId
        currentTab = TAB_CHAT
        streamPreview = ""
        chatStatus = ""
        lastRequestFailed = false
        render()
    }

    private fun confirmDeleteAll() {
        AlertDialog.Builder(this).setTitle(t("delete_all")).setMessage(t("confirm_delete_all"))
            .setPositiveButton(t("delete")) { _, _ -> deleteAllLocalData() }
            .setNegativeButton(t("cancel"), null).show()
    }

    private fun deleteAllLocalData() {
        app.agent.cancel()
        try { startService(Intent(this, FloatingAssistantService::class.java).setAction(FloatingAssistantService.ACTION_STOP)) } catch (_: Exception) { }
        app.voiceOutput.stop()
        app.database.deleteEverything()
        app.secrets.clear()
        app.settings.clearAll()
        conversationId = app.database.createConversation()
        app.settings.currentConversationId = conversationId
        modelCatalog = emptyList()
        modelCatalogLoaded = false
        modelFetchAttempted = false
        currentTab = TAB_CHAT
        render()
        toast(t("deleted"))
    }

    private fun buildModelsScreen(): View {
        prepareModelCatalog(app.settings.provider)
        val p = UiKit.palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 14f))
        }
        content.addView(UiKit.section(this, t("models")))
        val providerRow = UiKit.row(this)
        providerRow.addView(UiKit.text(this, t("choose_provider"), 12f, p.muted, true))
        providerRow.addView(providerSpinner { provider ->
            if (provider != app.settings.provider) {
                app.settings.provider = provider
                prepareModelCatalog(provider)
                render()
            }
        }, LinearLayout.LayoutParams(0, UiKit.dp(this, 42f), 1f))
        content.addView(providerRow)
        content.addView(UiKit.text(this, if (modelFreeOnly) t("free_filter_note") else if (app.settings.provider == AiProvider.GROQ) t("free_unknown") else t("pricing_note"), 11f, p.muted).apply { setPadding(0, UiKit.dp(this@MainActivity, 4f), 0, UiKit.dp(this@MainActivity, 7f)) })

        val actions = UiKit.row(this)
        actions.addView(UiKit.button(this, if (modelLoading) t("loading") else t("refresh"), primary = !modelLoading, compact = true) {
            refreshModels(app.settings.provider)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(UiKit.button(this, if (modelFreeOnly) t("all_models") else t("free_models"), primary = true, compact = true) {
            if (modelFreeOnly) { modelFreeOnly = false; modelSearchQuery = ""; render() } else openFreeModels()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(actions)
        content.addView(UiKit.space(this, 8))
        val search = UiKit.input(this, t("search_models")).apply { setText(modelSearchQuery) }
        content.addView(search)
        content.addView(UiKit.space(this, 8))
        if (modelError.isNotBlank()) {
            content.addView(UiKit.text(this, modelError, 12f, p.danger).apply { setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 8f)) })
        } else if (modelLoading) {
            content.addView(UiKit.text(this, t("loading"), 12f, p.muted))
        }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        modelResults = results
        content.addView(results)
        fillModelList()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { modelSearchQuery = s?.toString().orEmpty(); fillModelList() }
            override fun afterTextChanged(s: Editable?) { }
        })
        return scrollContainer(content)
    }

    private fun fillModelList() {
        val results = modelResults ?: return
        val p = UiKit.palette(this)
        results.removeAllViews()
        val selectedProvider = app.settings.provider
        val source = if (modelCatalogProvider == selectedProvider) modelCatalog else app.modelDiscovery.cached(selectedProvider)
        val filtered = source.filter { model ->
            (!modelFreeOnly || model.verifiedFree) && model.id != "openrouter/free" &&
                (modelSearchQuery.isBlank() || model.id.contains(modelSearchQuery, true) || model.name.contains(modelSearchQuery, true))
        }
        if (modelFreeOnly && selectedProvider == AiProvider.OPENROUTER) addFreeRouterCard(results)
        if (filtered.isEmpty()) {
            val message = if (modelFreeOnly) t("no_free_models") else t("no_models")
            results.addView(UiKit.text(this, message, 12f, p.muted).apply { setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, UiKit.dp(this@MainActivity, 8f)) })
        } else filtered.take(200).forEach { model -> addModelCard(results, selectedProvider, model) }
    }

    private fun maybeAutoLoadModels() {
        if (modelCatalogLoaded && modelCatalogProvider == app.settings.provider && modelCatalog.isNotEmpty()) return
        if (!modelFetchAttempted && !modelLoading) refreshModels(app.settings.provider)
    }

    private fun prepareModelCatalog(provider: AiProvider) {
        if (!modelCatalogLoaded || modelCatalogProvider != provider) {
            modelCatalogProvider = provider
            modelCatalog = app.modelDiscovery.cached(provider)
            modelCatalogLoaded = true
            modelFetchAttempted = false
            modelError = ""
        }
    }

    private fun openFreeModels() {
        app.settings.provider = AiProvider.OPENROUTER
        prepareModelCatalog(AiProvider.OPENROUTER)
        modelFreeOnly = true
        modelSearchQuery = ""
        modelFetchAttempted = false
        currentTab = TAB_MODELS
        refreshModels(AiProvider.OPENROUTER)
    }

    private fun refreshModels(provider: AiProvider) {
        if (modelLoading) return
        prepareModelCatalog(provider)
        modelFetchAttempted = true
        modelLoading = true
        modelError = ""
        if (currentTab == TAB_MODELS) render()
        val key = try { app.secrets.read(provider) } catch (e: Exception) {
            modelLoading = false
            modelError = e.message ?: t("network_error")
            if (currentTab == TAB_MODELS) render()
            return
        }
        app.modelDiscovery.refresh(provider, key) { result ->
            modelLoading = false
            if (modelCatalogProvider == provider) {
                result.onSuccess {
                    modelCatalog = it
                    modelError = ""
                    modelCatalogLoaded = true
                }.onFailure {
                    modelCatalog = app.modelDiscovery.cached(provider)
                    modelError = it.message ?: t("network_error")
                }
                if (currentTab == TAB_MODELS) render()
            }
        }
    }

    private fun addFreeRouterCard(container: LinearLayout) {
        val p = UiKit.palette(this)
        val card = UiKit.card(this, 15).apply { background = UiKit.rounded(p.accentSoft, UiKit.dp(this@MainActivity, 18f), p.accent, UiKit.dp(this@MainActivity, 1f)) }
        card.addView(UiKit.text(this, "✦  ${t("free_router")}", 15f, p.text, true))
        card.addView(UiKit.space(this, 5))
        card.addView(UiKit.text(this, "openrouter/free", 11f, p.accent, true))
        card.addView(UiKit.space(this, 4))
        card.addView(UiKit.text(this, t("free_router_note"), 11f, p.muted))
        card.addView(UiKit.space(this, 8))
        card.addView(UiKit.button(this, t("choose_model"), primary = true, compact = true) {
            selectModel(AiProvider.OPENROUTER, SelectedModel("openrouter/free", t("free_router")))
        })
        container.addView(card)
        container.addView(UiKit.space(this, 8))
    }

    private fun addModelCard(container: LinearLayout, provider: AiProvider, model: ModelInfo) {
        val p = UiKit.palette(this)
        val selected = app.settings.selectedModel(provider)?.id == model.id
        val card = UiKit.card(this, 14).apply {
            background = UiKit.rounded(if (selected) p.accentSoft else p.surface, UiKit.dp(this@MainActivity, 18f), if (selected) p.accent else p.border, UiKit.dp(this@MainActivity, 1f))
            isClickable = true
            isFocusable = true
            setOnClickListener { selectModel(provider, SelectedModel(model.id, model.name)) }
        }
        val heading = UiKit.row(this)
        heading.addView(UiKit.text(this, model.name, 15f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (model.verifiedFree) heading.addView(UiKit.text(this, "FREE", 10f, p.accent, true))
        card.addView(heading)
        card.addView(UiKit.space(this, 3))
        card.addView(UiKit.text(this, model.id, 11f, p.muted).apply { setTextIsSelectable(true) })
        card.addView(UiKit.space(this, 5))
        val pricing = if (provider == AiProvider.OPENROUTER && model.promptPrice != null && model.completionPrice != null) {
            "${t("pricing")}: \$${model.promptPrice} / \$${model.completionPrice} USD per token"
        } else t("free_unknown")
        card.addView(UiKit.text(this, pricing, 10.5f, if (model.verifiedFree) p.accent else p.muted))
        model.contextLength?.let { card.addView(UiKit.text(this, "${t("context")}: ${String.format(Locale.US, "%,d", it)} tokens", 10.5f, p.muted)) }
        if (model.capabilities.isNotEmpty()) {
            card.addView(UiKit.text(this, "${t("capabilities")}: ${model.capabilities.take(7).joinToString(", ")}", 10f, p.muted))
        }
        if (model.verifiedFree) card.addView(UiKit.text(this, t("free_verified"), 10f, p.accent, true))
        container.addView(card)
        container.addView(UiKit.space(this, 7))
    }

    private fun selectModel(provider: AiProvider, model: SelectedModel) {
        app.settings.provider = provider
        app.settings.selectModel(provider, model)
        modelFreeOnly = false
        currentTab = TAB_CHAT
        streamPreview = ""
        chatStatus = ""
        render()
        toast(t("model_selected"))
    }

    private fun buildPhoneScreen(): View {
        val p = UiKit.palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 14f))
        }
        content.addView(UiKit.section(this, t("phone_assistant")))
        val overlayOn = Settings.canDrawOverlays(this)
        val overlayCard = UiKit.card(this, 16)
        overlayCard.addView(UiKit.text(this, t("overlay"), 16f, p.text, true))
        overlayCard.addView(UiKit.space(this, 4))
        overlayCard.addView(UiKit.text(this, t("overlay_desc"), 12f, p.muted))
        overlayCard.addView(UiKit.text(this, if (overlayOn) t("overlay_on") else t("overlay_off"), 11f, if (overlayOn) p.accent else p.danger, true))
        overlayCard.addView(UiKit.space(this, 7))
        overlayCard.addView(UiKit.button(this, if (app.settings.overlayWasEnabled) t("disable_overlay") else t("enable_overlay"), primary = !app.settings.overlayWasEnabled, compact = true) {
            if (app.settings.overlayWasEnabled) stopOverlay() else enableOverlay()
        })
        if (!overlayOn) overlayCard.addView(UiKit.button(this, t("open_overlay_settings"), compact = true) { openOverlaySettings() })
        content.addView(overlayCard)
        content.addView(UiKit.space(this, 9))

        val accessOn = isAccessibilityEnabled()
        val accessibilityCard = UiKit.card(this, 16)
        accessibilityCard.addView(UiKit.text(this, t("accessibility"), 16f, p.text, true))
        accessibilityCard.addView(UiKit.space(this, 4))
        accessibilityCard.addView(UiKit.text(this, t("accessibility_desc"), 12f, p.muted))
        accessibilityCard.addView(UiKit.text(this, if (accessOn) t("accessibility_on") else t("accessibility_off"), 11f, if (accessOn) p.accent else p.muted, true))
        accessibilityCard.addView(UiKit.space(this, 7))
        accessibilityCard.addView(UiKit.button(this, t("open_accessibility_settings"), compact = true) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        content.addView(accessibilityCard)
        content.addView(UiKit.space(this, 9))

        val perms = UiKit.card(this, 16)
        perms.addView(UiKit.text(this, t("voice"), 16f, p.text, true))
        perms.addView(UiKit.text(this, t("speech_note"), 11f, p.muted))
        perms.addView(UiKit.button(this, t("microphone_permission"), compact = true) { requestRuntimePermission(Manifest.permission.RECORD_AUDIO, REQUEST_MIC) })
        perms.addView(UiKit.button(this, t("camera_permission"), compact = true) { requestRuntimePermission(Manifest.permission.CAMERA, REQUEST_CAMERA) })
        content.addView(perms)
        content.addView(UiKit.space(this, 10))

        content.addView(UiKit.section(this, t("recent_actions")))
        val actions = app.database.recentActions(30)
        if (actions.isEmpty()) content.addView(UiKit.text(this, t("no_actions"), 12f, p.muted))
        else actions.forEach { record ->
            val card = UiKit.card(this, 12)
            card.addView(UiKit.text(this, record.summary, 13f, p.text, true))
            card.addView(UiKit.text(this, record.result, 11f, p.muted))
            content.addView(card)
            content.addView(UiKit.space(this, 6))
        }
        content.addView(UiKit.card(this, 14).apply {
            addView(UiKit.text(this@MainActivity, t("action_settings_only"), 11f, p.muted))
            addView(UiKit.space(this@MainActivity, 4))
            addView(UiKit.text(this@MainActivity, t("phone_limits"), 11f, p.muted))
        })
        return scrollContainer(content)
    }

    private fun enableOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        app.settings.overlayWasEnabled = true
        val intent = Intent(this, FloatingAssistantService::class.java).setAction(FloatingAssistantService.ACTION_START)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        toast(t("enable_overlay"))
        render()
    }

    private fun stopOverlay() {
        try { startService(Intent(this, FloatingAssistantService::class.java).setAction(FloatingAssistantService.ACTION_STOP)) }
        catch (_: Exception) { stopService(Intent(this, FloatingAssistantService::class.java)); app.settings.overlayWasEnabled = false }
        render()
    }

    private fun openOverlaySettings() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        startActivity(intent)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val target = ComponentName(this, AiAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(target, ignoreCase = true) }
    }

    private fun requestRuntimePermission(permission: String, requestCode: Int) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            toast(t("permission_granted"))
        } else requestPermissions(arrayOf(permission), requestCode)
    }

    private fun buildSettingsScreen(): View {
        val p = UiKit.palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 14f))
        }
        content.addView(UiKit.section(this, t("settings")))
        content.addView(UiKit.text(this, t("api_title"), 16f, p.text, true))
        content.addView(UiKit.text(this, t("api_key_note"), 11f, p.muted))
        content.addView(UiKit.space(this, 8))
        content.addView(apiKeyCard(AiProvider.GROQ))
        content.addView(UiKit.space(this, 9))
        content.addView(apiKeyCard(AiProvider.OPENROUTER))
        content.addView(UiKit.space(this, 12))

        val preferences = UiKit.card(this, 16)
        preferences.addView(UiKit.text(this, t("provider_settings"), 16f, p.text, true))
        preferences.addView(UiKit.text(this, t("default_provider"), 11f, p.muted))
        preferences.addView(providerSpinner { provider -> app.settings.provider = provider })
        preferences.addView(UiKit.space(this, 7))
        preferences.addView(UiKit.text(this, t("language"), 11f, p.muted))
        preferences.addView(stringSpinner(
            listOf(t("english"), t("amharic")), if (app.settings.language == "am") 1 else 0
        ) { index ->
            app.settings.language = if (index == 1) "am" else "en"
            recreate()
        })
        preferences.addView(UiKit.space(this, 7))
        preferences.addView(UiKit.text(this, t("appearance"), 11f, p.muted))
        val themes = listOf(t("system_theme"), t("light_theme"), t("dark_theme"))
        val themeIndex = when (app.settings.theme) { "light" -> 1; "dark" -> 2; else -> 0 }
        preferences.addView(stringSpinner(themes, themeIndex) { index ->
            app.settings.theme = when (index) { 1 -> "light"; 2 -> "dark"; else -> "system" }
            recreate()
        })
        preferences.addView(UiKit.space(this, 6))
        val speak = CheckBox(this).apply {
            text = t("speak_responses")
            textSize = 13f
            setTextColor(p.text)
            if (Build.VERSION.SDK_INT >= 21) buttonTintList = android.content.res.ColorStateList.valueOf(p.accent)
            isChecked = app.settings.speakResponses
            setOnCheckedChangeListener { _, checked -> app.settings.speakResponses = checked }
        }
        preferences.addView(speak)
        preferences.addView(UiKit.text(this, t("speech_note"), 10.5f, p.muted))
        preferences.addView(UiKit.space(this, 7))
        val displayName = UiKit.input(this, t("display_name")).apply { setText(app.settings.localDisplayName) }
        preferences.addView(displayName)
        preferences.addView(UiKit.button(this, t("save_key"), compact = true) {
            app.settings.localDisplayName = displayName.text.toString()
            toast(t("saved"))
        })
        content.addView(preferences)
        content.addView(UiKit.space(this, 10))

        val privacy = UiKit.card(this, 16)
        privacy.addView(UiKit.text(this, t("privacy"), 16f, p.text, true))
        privacy.addView(UiKit.space(this, 5))
        privacy.addView(UiKit.text(this, t("privacy_warning"), 12f, p.muted))
        privacy.addView(UiKit.space(this, 7))
        privacy.addView(UiKit.text(this, t("provider_disclosure"), 12f, p.muted))
        privacy.addView(UiKit.space(this, 7))
        privacy.addView(UiKit.text(this, t("screen_disclosure"), 12f, p.muted))
        privacy.addView(UiKit.space(this, 7))
        privacy.addView(UiKit.text(this, t("local_storage_note"), 11f, p.muted))
        privacy.addView(UiKit.space(this, 7))
        privacy.addView(UiKit.text(this, t("speech_note"), 11f, p.muted))
        privacy.addView(UiKit.space(this, 7))
        privacy.addView(UiKit.text(this, t("no_account"), 11f, p.muted))
        privacy.addView(UiKit.space(this, 8))
        privacy.addView(UiKit.button(this, t("clear_model_cache"), compact = true) {
            app.database.clearModelCache()
            modelCatalog = emptyList(); modelCatalogLoaded = false; modelFetchAttempted = false
            toast(t("deleted"))
        })
        privacy.addView(UiKit.button(this, t("delete_all"), danger = true, compact = true) { confirmDeleteAll() })
        content.addView(privacy)
        content.addView(UiKit.space(this, 8))
        content.addView(UiKit.text(this, t("install_note"), 10.5f, p.muted))
        return scrollContainer(content)
    }

    private fun apiKeyCard(provider: AiProvider): View {
        val p = UiKit.palette(this)
        val card = UiKit.card(this, 15)
        val title = if (provider == AiProvider.GROQ) t("groq_key") else t("openrouter_key")
        card.addView(UiKit.text(this, title, 15f, p.text, true))
        val savedLabel = if (app.secrets.hasKey(provider)) t("key_saved") else t("key_missing")
        val priorTest = app.settings.connectionStatus(provider)
        val status = UiKit.text(this, listOfNotNull(savedLabel, priorTest).joinToString(" · "), 10.5f, if (app.secrets.hasKey(provider)) p.accent else p.muted)
        card.addView(status)
        val edit = UiKit.input(this, t("key_placeholder")).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
        }
        card.addView(edit)
        val firstRow = UiKit.row(this)
        val visibility = UiKit.button(this, t("show"), compact = true)
        visibility.setOnClickListener {
            val visible = edit.transformationMethod is PasswordTransformationMethod
            edit.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
            edit.inputType = if (visible) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            edit.setSelection(edit.text.length)
            visibility.text = if (visible) t("hide") else t("show")
        }
        firstRow.addView(visibility)
        firstRow.addView(UiKit.button(this, t("save_key"), primary = true, compact = true) {
            val value = edit.text.toString()
            if (value.isBlank()) {
                status.text = t("key_placeholder")
                status.setTextColor(p.danger)
            } else try {
                app.secrets.save(provider, value)
                app.settings.clearConnectionResult(provider)
                edit.setText("")
                status.text = t("key_saved")
                status.setTextColor(p.accent)
                toast(t("saved"))
            } catch (e: Exception) {
                status.text = e.message ?: t("network_error")
                status.setTextColor(p.danger)
            }
        })
        card.addView(firstRow)

        val secondRow = UiKit.row(this)
        secondRow.addView(UiKit.button(this, t("test_key"), compact = true) {
            val key = edit.text.toString().trim().ifBlank {
                try { app.secrets.read(provider).orEmpty() } catch (e: Exception) {
                    status.text = e.message ?: t("network_error"); status.setTextColor(p.danger); ""
                }
            }
            if (key.isBlank()) {
                status.text = "Enter or save an API key before testing."
                status.setTextColor(p.danger)
            } else {
                status.text = t("loading")
                status.setTextColor(p.muted)
                app.modelDiscovery.refresh(provider, key) { result ->
                    result.onSuccess { models ->
                        app.settings.setConnectionResult(provider, true, "${models.size} models")
                        if (modelCatalogProvider == provider) { modelCatalog = models; modelCatalogLoaded = true; modelFetchAttempted = true }
                        status.text = "${t("connection_ok")} ${models.size} models loaded."
                        status.setTextColor(p.accent)
                    }.onFailure { error ->
                        val detail = error.message ?: t("network_error")
                        app.settings.setConnectionResult(provider, false, detail)
                        status.text = detail
                        status.setTextColor(p.danger)
                    }
                }
            }
        })
        secondRow.addView(UiKit.button(this, t("delete_key"), danger = true, compact = true) {
            if (!app.secrets.hasKey(provider)) {
                toast(t("key_missing"))
            } else AlertDialog.Builder(this).setTitle(t("delete_key"))
                .setMessage(t("delete_key_confirm").replace("{provider}", provider.displayName))
                .setPositiveButton(t("delete")) { _, _ ->
                    app.secrets.delete(provider)
                    app.settings.clearConnectionResult(provider)
                    status.text = t("key_missing")
                    status.setTextColor(p.muted)
                    toast(t("deleted"))
                }.setNegativeButton(t("cancel"), null).show()
        })
        card.addView(secondRow)
        return card
    }

    private fun providerSpinner(onChanged: (AiProvider) -> Unit): Spinner {
        val values = AiProvider.values().map { it.displayName }
        val spinner = Spinner(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.adapter = adapter
        spinner.setSelection(AiProvider.values().indexOf(app.settings.provider).coerceAtLeast(0))
        spinner.background = UiKit.rounded(UiKit.palette(this).raised, UiKit.dp(this, 12f), UiKit.palette(this).border, UiKit.dp(this, 1f))
        spinner.setPadding(UiKit.dp(this, 8f), 0, UiKit.dp(this, 8f), 0)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                AiProvider.values().getOrNull(position)?.let(onChanged)
            }
        }
        return spinner
    }

    private fun stringSpinner(values: List<String>, selectedIndex: Int, onSelected: (Int) -> Unit): Spinner {
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.setSelection(selectedIndex.coerceIn(0, values.lastIndex))
        spinner.background = UiKit.rounded(UiKit.palette(this).raised, UiKit.dp(this, 12f), UiKit.palette(this).border, UiKit.dp(this, 1f))
        spinner.setPadding(UiKit.dp(this, 8f), 0, UiKit.dp(this, 8f), 0)
        var ignoreInitialSelection = true
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ignoreInitialSelection) ignoreInitialSelection = false else onSelected(position)
            }
        }
        return spinner
    }

    private fun scrollContainer(content: View): ScrollView = ScrollView(this).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(content, ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun redactSecretsForExport(source: String): String {
        var text = source
        AiProvider.values().forEach { provider ->
            val secret = runCatching { app.secrets.read(provider) }.getOrNull()
            if (!secret.isNullOrBlank()) text = text.replace(secret, "[REDACTED API KEY]")
        }
        return text.replace(Regex("(?i)\\b(?:gsk_|sk-or-v1-)[A-Za-z0-9_-]{16,}\\b"), "[REDACTED API KEY]")
    }

    private fun copyText(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("MY AI PHONE response", text))
        toast(t("copied"))
    }

    private fun displayDate(timestamp: Long): String = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(timestamp))
    private fun t(key: String): String = UiStrings.text(this, key)
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun isSystemDark(): Boolean = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    companion object {
        private const val TAB_CHAT = "chat"
        private const val TAB_HISTORY = "history"
        private const val TAB_MODELS = "models"
        private const val TAB_PHONE = "phone"
        private const val TAB_SETTINGS = "settings"
        private const val REQUEST_MIC = 1001
        private const val REQUEST_CAMERA = 1002
    }
}
