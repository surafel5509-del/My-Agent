package com.myaiphone.ui.main

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.myaiphone.R
import com.myaiphone.agent.ChatUiState
import com.myaiphone.core.AppError
import com.myaiphone.core.AppLanguage
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.core.VoiceLanguage
import com.myaiphone.data.local.ConversationEntity
import com.myaiphone.databinding.ActivityMainBinding
import com.myaiphone.databinding.DialogVoicePreviewBinding
import com.myaiphone.ui.chat.MessageAdapter
import com.myaiphone.ui.conversations.ConversationAdapter
import com.myaiphone.ui.models.ModelPickerActivity
import com.myaiphone.ui.settings.ActionLogActivity
import com.myaiphone.ui.settings.SettingsActivity
import com.myaiphone.util.UiUtils
import com.myaiphone.voice.SpeechFailure
import com.myaiphone.voice.SpeechInput
import com.myaiphone.voice.SpeechOutput
import io.noties.markwon.Markwon
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var messageAdapter: MessageAdapter
    private lateinit var conversationAdapter: ConversationAdapter
    private lateinit var speechInput: SpeechInput
    private lateinit var speechOutput: SpeechOutput
    private val markwon by lazy { Markwon.create(this) }

    private val controller get() = ServiceLocator.assistant
    private var lastState: ChatUiState? = null
    private var lastSpokenId: String? = null
    private var shownConfirmationId: String? = null
    private var listening = false

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else snack(getString(R.string.mic_permission_needed))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (!Prefs.onboardingDone()) {
            startActivity(Intent(this, com.myaiphone.ui.setup.SetupActivity::class.java))
        }
        setupList()
        setupSuggestions()
        setupScrollFab()
        setupDrawer()
        setupComposer()
        setupVoice()
        setupChips()
        setupToolbar()
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { com.myaiphone.data.repo.AccountSync.syncIfNeeded() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { controller.state.collect { render(it) } }
                launch {
                    ServiceLocator.conversations.observeConversations().collect {
                        conversationAdapter.submit(it)
                        if (it.isEmpty() && controller.state.value.conversationId != null) return@collect
                    }
                }
            }
        }
        updateAccount()
    }

    override fun onDestroy() {
        speechInput.destroy()
        speechOutput.shutdown()
        super.onDestroy()
    }

    // ---- setup ----

    private fun setupList() {
        messageAdapter = MessageAdapter(markwon) { text ->
            copyToClipboard(text)
        }
        binding.messagesList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply { stackFromEnd = true }
            adapter = messageAdapter
            itemAnimator = null
        }
        conversationAdapter = ConversationAdapter(
            onOpen = { conv ->
                controller.open(conv.id)
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            },
            onMore = { conv -> showConversationActions(conv) }
        )
        binding.conversationsList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = conversationAdapter
        }
    }

    /** Empty-state shortcuts: one tap fills and sends a real, copyable request. */
    private fun setupSuggestions() {
        listOf(binding.suggestion1, binding.suggestion2, binding.suggestion3, binding.suggestion4)
            .forEach { chip ->
                chip.setOnClickListener {
                    binding.messageInput.setText(chip.text)
                    binding.messageInput.setSelection(chip.text.length)
                    sendCurrentText()
                }
            }
    }

    /** Keeps "jump to latest" visible only when the reader has scrolled up. */
    private fun setupScrollFab() {
        binding.messagesList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lastVisible = (recyclerView.layoutManager as? LinearLayoutManager)
                    ?.findLastVisibleItemPosition() ?: return
                val total = messageAdapter.itemCount
                val show = total > 0 && lastVisible < total - 2
                binding.scrollToBottomButton.visibility = if (show) View.VISIBLE else View.GONE
            }
        })
        binding.scrollToBottomButton.setOnClickListener {
            if (messageAdapter.itemCount > 0) {
                binding.messagesList.smoothScrollToPosition(messageAdapter.itemCount - 1)
            }
        }
    }

    private fun setupDrawer() {
        binding.newChatButton.setOnClickListener {
            controller.newConversation()
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        binding.settingsButton.setOnClickListener { openSettings() }
        binding.actionHistoryButton.setOnClickListener {
            startActivity(Intent(this, ActionLogActivity::class.java))
        }
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_new_chat -> {
                    controller.newConversation()
                    true
                }
                R.id.action_agent -> {
                    startActivity(android.content.Intent(this, com.myaiphone.ui.agent.AgentActivity::class.java))
                    true
                }

                R.id.action_ondevice -> {
                    startActivity(android.content.Intent(this, com.myaiphone.ui.ondevice.OnDeviceActivity::class.java))
                    true
                }

                R.id.action_settings -> {
                    openSettings()
                    true
                }
                R.id.action_history -> {
                    startActivity(Intent(this, ActionLogActivity::class.java))
                    true
                }
                R.id.action_floating -> {
                    startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_SECTION, "assistant"))
                    true
                }
                else -> false
            }
        }
    }

    private fun setupChips() {
        binding.providerChip.setOnClickListener { showProviderDialog() }
        binding.modelChip.setOnClickListener { openModelPicker() }
        binding.freeModelsButton.setOnClickListener { pickFreeModels() }
        binding.emptyModelsButton.setOnClickListener { openModelPicker() }
    }

    private fun setupComposer() {
        binding.sendButton.setOnClickListener { sendCurrentText() }
        binding.stopButton.setOnClickListener {
            controller.stop()
            speechOutput.stop()
        }
        binding.messageInput.setOnEditorActionListener { v, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentText()
                true
            } else false
        }
        binding.messageInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                updateComposerButtons(streaming = lastState?.isBusy == true)
            }
        })
        binding.errorBannerAction.setOnClickListener { handleErrorAction(lastState?.error) }
        updateComposerButtons(streaming = false)
    }

    private fun setupVoice() {
        speechInput = SpeechInput(this)
        speechOutput = SpeechOutput(this)
        speechOutput.onUnavailable = { snack(getString(R.string.tts_unavailable)) }

        speechInput.onListeningChanged = { isListening ->
            listening = isListening
            binding.micButton.setBackgroundResource(if (isListening) R.drawable.bg_bubble else R.drawable.bg_input)
            if (isListening) {
                showStatus(getString(R.string.listening))
            } else if (lastState?.statusText.isNullOrBlank()) {
                showStatus(null)
            }
        }
        speechInput.onResult = { text ->
            listening = false
            binding.micButton.setBackgroundResource(R.drawable.bg_input)
            showStatus(null)
            if (Prefs.voicePreview()) {
                showVoicePreview(text)
            } else {
                controller.send(text)
            }
        }
        speechInput.onFailure = { failure, _ ->
            listening = false
            binding.micButton.setBackgroundResource(R.drawable.bg_input)
            showStatus(null)
            val message = when (failure) {
                SpeechFailure.UNAVAILABLE -> getString(R.string.speech_unavailable)
                SpeechFailure.LANGUAGE_UNSUPPORTED -> getString(R.string.speech_not_supported_lang)
                SpeechFailure.PERMISSION -> getString(R.string.mic_permission_needed)
                SpeechFailure.NETWORK -> getString(R.string.error_network)
                SpeechFailure.NO_MATCH -> getString(R.string.speech_error, getString(R.string.speech_unavailable))
                SpeechFailure.CANCELLED -> ""
                else -> getString(R.string.error_generic)
            }
            snack(message)
        }
        binding.micButton.setOnClickListener {
            if (listening) {
                speechInput.stop()
            } else if (!com.myaiphone.phone.Permissions.hasMic(this)) {
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                startListening()
            }
        }
    }

    private fun startListening() {
        if (!speechInput.isAvailable()) {
            snack(getString(R.string.speech_unavailable))
            return
        }
        speechInput.start(Prefs.voiceLanguage())
    }

    private fun showVoicePreview(text: String) {
        val dialogBinding = DialogVoicePreviewBinding.inflate(layoutInflater)
        dialogBinding.previewInput.setText(text)
        dialogBinding.previewInput.setSelection(text.length)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.voice_preview_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.voice_preview_send) { _, _ ->
                val edited = dialogBinding.previewInput.text?.toString()?.trim().orEmpty()
                if (edited.isNotEmpty()) controller.send(edited)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- render ----

    private fun render(state: ChatUiState) {
        val previous = lastState
        lastState = state

        binding.emptyState.visibility = if (state.messages.isEmpty() && state.streamingText.isEmpty()) View.VISIBLE else View.GONE
        messageAdapter.submit(state.messages)
        messageAdapter.submitStreaming(
            when {
                state.streamingText.isNotEmpty() -> state.streamingText
                state.isBusy -> ""
                else -> null
            }
        )
        if (isNearBottom()) {
            binding.messagesList.scrollToPosition((messageAdapter.itemCount - 1).coerceAtLeast(0))
            binding.scrollToBottomButton.visibility = View.GONE
        }

        binding.providerChip.text = state.provider.label
        val modelLabel = Prefs.modelLabel() ?: state.provider.let { getString(R.string.choose_model) }
        binding.modelChip.text = modelLabel
        binding.modelChip.contentDescription = getString(R.string.model_selected, modelLabel)

        updateComposerButtons(state.isBusy)
        showStatus(state.statusText)

        val error = state.error
        if (error != null) {
            binding.errorBanner.visibility = View.VISIBLE
            binding.errorBannerText.text = UiUtils.errorMessage(this, error)
            binding.errorBannerAction.setText(UiUtils.errorActionLabel(error))
        } else {
            binding.errorBanner.visibility = View.GONE
        }

        state.confirmation?.let { pending ->
            if (shownConfirmationId != pending.id) {
                shownConfirmationId = pending.id
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.tool_confirm_title)
                    .setMessage(getString(R.string.tool_confirm_body, pending.summary))
                    .setPositiveButton(R.string.tool_confirm_run) { _, _ ->
                        controller.respondToConfirmation(true)
                    }
                    .setNegativeButton(R.string.cancel) { _, _ ->
                        controller.respondToConfirmation(false)
                    }
                    .setOnCancelListener { controller.respondToConfirmation(false) }
                    .show()
            }
        }

        if (previous != null && previous.isBusy && !state.isBusy) {
            maybeSpeak(state)
        }
    }

    private fun maybeSpeak(state: ChatUiState) {
        if (!Prefs.ttsEnabled()) return
        val last = state.messages.lastOrNull { it.role == "ASSISTANT" } ?: return
        if (last.id == lastSpokenId) return
        lastSpokenId = last.id
        val lang = if (Prefs.appLanguage() == AppLanguage.AMHARIC) "am" else null
        speechOutput.speak(last.text, lang)
    }

    /** True when the newest message is already visible (or the list is short). */
    private fun isNearBottom(): Boolean {
        val manager = binding.messagesList.layoutManager as? LinearLayoutManager ?: return true
        val last = manager.findLastVisibleItemPosition()
        return last >= messageAdapter.itemCount - 2 || messageAdapter.itemCount == 0
    }

    private fun updateComposerButtons(streaming: Boolean) {
        val hasText = binding.messageInput.text?.toString()?.isNotBlank() == true
        binding.sendButton.visibility = if (hasText && !streaming) View.VISIBLE else View.GONE
        binding.stopButton.visibility = if (streaming) View.VISIBLE else View.GONE
        binding.micButton.visibility = if (hasText) View.GONE else View.VISIBLE
    }

    private fun showStatus(text: String?) {
        if (text.isNullOrBlank()) {
            binding.statusPill.visibility = View.GONE
        } else {
            binding.statusPill.visibility = View.VISIBLE
            binding.statusPill.text = text
        }
    }

    // ---- actions ----

    private fun sendCurrentText() {
        val text = binding.messageInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        binding.messageInput.setText("")
        UiUtils.hideKeyboard(binding.messageInput)
        if (Prefs.modelId() == null && !Prefs.autoFreeModel()) {
            snack(getString(R.string.choose_model))
            openModelPicker()
            return
        }
        controller.send(text)
    }

    private fun openModelPicker() {
        startActivity(
            Intent(this, ModelPickerActivity::class.java)
                .putExtra(ModelPickerActivity.EXTRA_PROVIDER, controller.state.value.provider.id)
        )
    }

    private fun showProviderDialog() {
        val providers = com.myaiphone.ai.Provider.entries.toTypedArray()
        val labels = providers.map { it.label }.toTypedArray()
        val current = providers.indexOf(controller.state.value.provider)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.provider)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                val chosen = providers[which]
                dialog.dismiss()
                if (chosen != controller.state.value.provider) {
                    controller.selectProvider(chosen)
                    Prefs.setModel(null, null)
                    openModelPicker()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickFreeModels() {
        showStatus(getString(R.string.loading))
        lifecycleScope.launch {
            val result = controller.pickVerifiedFreeModel(forceRefresh = true)
            showStatus(null)
            result.onSuccess { model ->
                if (model == null) snack(getString(R.string.no_free_models))
                else snack(getString(R.string.model_selected, model.displayName))
            }.onFailure { t ->
                snack(
                    when (val msg = t.message) {
                        null -> getString(R.string.error_generic)
                        else -> msg
                    }
                )
            }
        }
    }

    private fun handleErrorAction(error: AppError?) {
        when (error?.kind) {
            ErrorKind.AUTH -> {
                startActivity(Intent(this, com.myaiphone.ui.auth.LoginActivity::class.java))
            }
            ErrorKind.CONFIG, ErrorKind.RATE_LIMIT, ErrorKind.MODEL_UNAVAILABLE -> openModelPicker()
            else -> controller.clearError()
        }
    }

    private fun showConversationActions(conversation: ConversationEntity) {
        MaterialAlertDialogBuilder(this)
            .setTitle(conversation.title)
            .setItems(
                arrayOf(getString(R.string.rename), getString(R.string.delete))
            ) { _, which ->
                if (which == 0) {
                    showRenameDialog(conversation)
                } else {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.delete_conversation)
                        .setMessage(R.string.delete_conversation_body)
                        .setPositiveButton(R.string.delete) { _, _ ->
                            lifecycleScope.launch { controller.deleteConversation(conversation.id) }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    private fun showRenameDialog(conversation: ConversationEntity) {
        val input = TextInputEditText(this).apply {
            setText(conversation.title)
            setSelection(text?.length ?: 0)
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename_conversation)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val title = input.text?.toString()?.trim().orEmpty()
                if (title.isNotEmpty()) lifecycleScope.launch { controller.renameConversation(conversation.id, title) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun updateAccount() {
        val session = ServiceLocator.auth.currentSession()
        binding.drawerAccount.text = when {
            session == null -> getString(R.string.sign_in)
            else -> getString(R.string.account_signed_in_as, session.email.ifBlank { session.displayName ?: "" })
        }
        conversationAdapter.selectedId = controller.state.value.conversationId
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("MY AI PHONE", text))
        snack(getString(R.string.copied))
    }

    private fun snack(message: String) {
        if (message.isBlank()) return
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
        Log.d("snack: $message")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        } else {
            super.onBackPressed()
        }
    }
}
