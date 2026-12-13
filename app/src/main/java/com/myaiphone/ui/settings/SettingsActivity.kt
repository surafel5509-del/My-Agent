package com.myaiphone.ui.settings

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.myaiphone.R
import com.myaiphone.ai.Provider
import com.myaiphone.core.AppLanguage
import com.myaiphone.core.KeyRules
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.core.ThemeMode
import com.myaiphone.core.VoiceLanguage
import com.myaiphone.databinding.ActivitySettingsBinding
import com.myaiphone.phone.Permissions
import com.myaiphone.service.FloatingAssistantService
import com.myaiphone.ui.auth.LoginActivity
import com.myaiphone.ui.models.ModelPickerActivity
import com.myaiphone.util.UiUtils
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.versionText.text = getString(R.string.version_label, com.myaiphone.BuildConfig.APP_VERSION_LABEL)

        setupAccount()
        setupAppearance()
        setupAi()
        setupApiKeys()
        setupVoice()
        setupAssistant()
        setupData()

        if (intent.getStringExtra(EXTRA_SECTION) == "assistant") {
            binding.floatingSwitch.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshValues()
    }

    private fun setupAccount() {
        binding.signOutButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sign_out)
                .setMessage(R.string.sign_out_confirm)
                .setPositiveButton(R.string.sign_out) { _, _ ->
                    lifecycleScope.launch {
                        ServiceLocator.auth.signOut()
                        com.myaiphone.data.repo.AccountSync.onSignedOut()
                        startActivity(
                            Intent(this@SettingsActivity, LoginActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        )
                        finish()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        binding.deleteAccountButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_account)
                .setMessage(R.string.delete_account_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    lifecycleScope.launch {
                        val result = ServiceLocator.edge.deleteAccount()
                        ServiceLocator.assistant.deleteEverything()
                        Prefs.clearAll()
                        ServiceLocator.sessionStore.clear()
                        com.myaiphone.data.repo.AccountSync.onSignedOut()
                        snack(
                            if (result) getString(R.string.delete_account)
                            else getString(R.string.error_generic)
                        )
                        if (result) {
                            startActivity(
                                Intent(this@SettingsActivity, LoginActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            )
                            finish()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun setupAppearance() {
        binding.themeRow.setOnClickListener {
            val modes = ThemeMode.entries.toTypedArray()
            val labels = arrayOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_theme)
                .setSingleChoiceItems(labels, modes.indexOf(Prefs.themeMode())) { dialog, which ->
                    dialog.dismiss()
                    Prefs.setThemeMode(modes[which])
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        binding.languageRow.setOnClickListener {
            val options = AppLanguage.entries.toTypedArray()
            val labels = arrayOf(getString(R.string.language_system), getString(R.string.language_english), getString(R.string.language_amharic))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_language)
                .setSingleChoiceItems(labels, options.indexOf(Prefs.appLanguage())) { dialog, which ->
                    dialog.dismiss()
                    Prefs.setAppLanguage(options[which])
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun setupAi() {
        binding.providerRow.setOnClickListener {
            val providers = com.myaiphone.ai.Provider.entries.toTypedArray()
            val labels = providers.map { it.label }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.provider)
                .setSingleChoiceItems(labels, providers.indexOf(com.myaiphone.ai.Provider.current())) { dialog, which ->
                    dialog.dismiss()
                    val chosen = providers[which]
                    Prefs.setProvider(chosen.id)
                    ServiceLocator.assistant.selectProvider(chosen)
                    Prefs.setModel(null, null)
                    refreshValues()
                    startActivity(Intent(this, ModelPickerActivity::class.java).putExtra(ModelPickerActivity.EXTRA_PROVIDER, chosen.id))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        binding.modelRow.setOnClickListener {
            startActivity(
                Intent(this, ModelPickerActivity::class.java)
                    .putExtra(ModelPickerActivity.EXTRA_PROVIDER, Prefs.provider())
            )
        }
        binding.autoFreeSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoFreeModel(checked)
        }
        binding.freeModelsButton.setOnClickListener {
            binding.freeModelsButton.isEnabled = false
            lifecycleScope.launch {
                val result = ServiceLocator.assistant.pickVerifiedFreeModel(forceRefresh = true)
                binding.freeModelsButton.isEnabled = true
                result.onSuccess { model ->
                    if (model == null) snack(getString(R.string.no_free_models))
                    else snack(getString(R.string.model_selected, model.displayName))
                }.onFailure { t ->
                    snack(t.message ?: getString(R.string.error_generic))
                }
                refreshValues()
            }
        }
    }

    /**
     * Optional bring-your-own-key block. Saving a key makes the app call the provider
     * directly; removing it falls back to the app's Edge Function gateway.
     */
    private fun setupApiKeys() {
        val keys = ServiceLocator.apiKeys
        binding.saveKeysButton.setOnClickListener {
            val entered = mutableMapOf<Provider, String>()
            val openRouter = binding.openRouterKeyInput.text?.toString().orEmpty()
            val groq = binding.groqKeyInput.text?.toString().orEmpty()

            var problem: String? = null
            if (KeyRules.sanitize(openRouter).isNotEmpty()) {
                val key = KeyRules.sanitize(openRouter)
                if (KeyRules.looksValid(key)) entered[Provider.OPENROUTER] = key else problem = getString(R.string.api_keys_invalid)
            }
            if (KeyRules.sanitize(groq).isNotEmpty()) {
                val key = KeyRules.sanitize(groq)
                if (KeyRules.looksValid(key)) entered[Provider.GROQ] = key else problem = getString(R.string.api_keys_invalid)
            }

            if (problem != null) {
                snack(problem)
                return@setOnClickListener
            }
            if (entered.isEmpty()) {
                snack(getString(R.string.api_keys_invalid))
                return@setOnClickListener
            }

            var warning: String? = null
            entered.forEach { (provider, key) ->
                keys.save(provider, key)
                if (!KeyRules.prefixMatches(provider, key)) {
                    warning = getString(
                        R.string.api_keys_prefix_warning,
                        provider.label,
                        if (provider == Provider.OPENROUTER) "sk-or-" else "gsk_"
                    )
                }
            }
            binding.openRouterKeyInput.text?.clear()
            binding.groqKeyInput.text?.clear()
            snack(warning ?: getString(R.string.api_keys_saved))
            refreshValues()
        }

        binding.clearKeysButton.setOnClickListener {
            if (!ServiceLocator.apiKeys.anyStored()) {
                snack(getString(R.string.api_keys_cleared))
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_keys)
                .setMessage(R.string.clear_keys_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    ServiceLocator.apiKeys.clearAll()
                    binding.openRouterKeyInput.text?.clear()
                    binding.groqKeyInput.text?.clear()
                    snack(getString(R.string.api_keys_cleared))
                    refreshValues()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun setupVoice() {
        binding.ttsSwitch.setOnCheckedChangeListener { _, checked -> Prefs.setTtsEnabled(checked) }
        binding.previewSwitch.setOnCheckedChangeListener { _, checked -> Prefs.setVoicePreview(checked) }
        binding.voiceLanguageRow.setOnClickListener {
            val options = VoiceLanguage.entries.toTypedArray()
            val labels = arrayOf(getString(R.string.auto_detect), getString(R.string.language_english), getString(R.string.language_amharic))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.voice_language)
                .setSingleChoiceItems(labels, options.indexOf(Prefs.voiceLanguage())) { dialog, which ->
                    dialog.dismiss()
                    Prefs.setVoiceLanguage(options[which])
                    refreshValues()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun setupAssistant() {
        binding.floatingSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (!Permissions.canDrawOverlays(this)) {
                    binding.floatingSwitch.isChecked = false
                    snack(getString(R.string.overlay_permission_needed))
                    startActivity(Permissions.overlaySettingsIntent(this))
                } else {
                    Prefs.setFloatingDesired(true)
                    FloatingAssistantService.start(this)
                    snack(getString(R.string.floating_active))
                }
            } else {
                Prefs.setFloatingDesired(false)
                FloatingAssistantService.stop(this)
            }
            refreshValues()
        }

        binding.overlayRow.setOnClickListener {
            if (Permissions.canDrawOverlays(this)) {
                snack(getString(R.string.granted))
            } else {
                startActivity(Permissions.overlaySettingsIntent(this))
            }
        }

        binding.accessibilityRow.setOnClickListener {
            if (Permissions.isAccessibilityEnabled(this)) {
                startActivity(Permissions.accessibilitySettingsIntent())
            } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.setup_accessibility_title)
                    .setMessage(R.string.accessibility_service_description)
                    .setPositiveButton(R.string.continue_label) { _, _ ->
                        Prefs.setHasSeenAccessibilityDisclosure(true)
                        startActivity(Permissions.accessibilitySettingsIntent())
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }

        binding.toolsSwitch.setOnCheckedChangeListener { _, checked -> Prefs.setToolsEnabled(checked) }
        binding.historyRow.setOnClickListener { startActivity(Intent(this, ActionLogActivity::class.java)) }
    }

    private fun setupData() {
        binding.clearHistoryButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_history)
                .setMessage(R.string.clear_history_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    lifecycleScope.launch {
                        ServiceLocator.assistant.deleteEverything()
                        snack(getString(R.string.clear_history))
                        refreshValues()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun refreshValues() {
        val session = ServiceLocator.auth.currentSession()
        binding.accountEmail.text = when {
            session == null -> getString(R.string.sign_in)
            session.email.isNotBlank() -> getString(R.string.account_signed_in_as, session.email)
            else -> session.displayName ?: ""
        }

        binding.themeValue.text = when (Prefs.themeMode()) {
            ThemeMode.SYSTEM -> getString(R.string.theme_system)
            ThemeMode.LIGHT -> getString(R.string.theme_light)
            ThemeMode.DARK -> getString(R.string.theme_dark)
        }
        binding.languageValue.text = when (Prefs.appLanguage()) {
            AppLanguage.SYSTEM -> getString(R.string.language_system)
            AppLanguage.ENGLISH -> getString(R.string.language_english)
            AppLanguage.AMHARIC -> getString(R.string.language_amharic)
        }
        binding.providerValue.text = com.myaiphone.ai.Provider.current().label
        binding.modelValue.text = Prefs.modelLabel() ?: getString(R.string.choose_model)
        binding.autoFreeSwitch.isChecked = Prefs.autoFreeModel()
        binding.autoFreeSwitch.jumpDrawablesToCurrentState()

        binding.ttsSwitch.isChecked = Prefs.ttsEnabled()
        binding.previewSwitch.isChecked = Prefs.voicePreview()
        binding.voiceLanguageValue.text = when (Prefs.voiceLanguage()) {
            VoiceLanguage.AUTO -> getString(R.string.auto_detect)
            VoiceLanguage.ENGLISH -> getString(R.string.language_english)
            VoiceLanguage.AMHARIC -> getString(R.string.language_amharic)
        }

        binding.floatingSwitch.isChecked = Prefs.floatingDesired() && Permissions.canDrawOverlays(this)
        binding.floatingStatus.text = when {
            !Prefs.floatingDesired() -> getString(R.string.floating_stop)
            !Permissions.canDrawOverlays(this) -> getString(R.string.overlay_permission_needed)
            FloatingAssistantService.isRunning -> getString(R.string.floating_active)
            else -> getString(R.string.not_granted)
        }
        binding.overlayStatus.text =
            if (Permissions.canDrawOverlays(this)) getString(R.string.granted) else getString(R.string.not_granted)
        binding.accessibilityStatus.text =
            if (Permissions.isAccessibilityEnabled(this)) getString(R.string.granted) else getString(R.string.not_granted)
        val activeProvider = Provider.current()
        val keys = ServiceLocator.apiKeys
        binding.apiModeText.text =
            if (keys.has(activeProvider)) getString(R.string.keys_mode_local, activeProvider.label)
            else getString(R.string.keys_mode_gateway)
        binding.openRouterKeyLayout.helperText = keys.masked(Provider.OPENROUTER)
            ?.let { getString(R.string.keys_saved_as, it) }
        binding.groqKeyLayout.helperText = keys.masked(Provider.GROQ)
            ?.let { getString(R.string.keys_saved_as, it) }

        binding.toolsSwitch.isChecked = Prefs.toolsEnabled()
        binding.toolsSwitch.jumpDrawablesToCurrentState()
    }

    private fun snack(message: String) {
        if (message.isBlank()) return
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_SECTION = "section"
    }
}
