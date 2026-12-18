package com.myaiphone.ui.setup

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myaiphone.R
import com.myaiphone.core.Prefs
import com.myaiphone.databinding.ActivitySetupBinding
import com.myaiphone.phone.Permissions
import com.myaiphone.ui.main.MainActivity

/**
 * Step-by-step consent wizard. Every permission is explained before it is requested,
 * and each one can be skipped.
 */
class SetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupBinding
    private var step = 0

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    private val steps = listOf(
        Step(R.drawable.ic_sparkle, R.string.setup_welcome_title, R.string.setup_welcome_body, Action.NONE),
        Step(R.drawable.ic_sparkle, R.string.setup_mic_title, R.string.setup_mic_body, Action.MIC),
        Step(R.drawable.ic_open_in_app, R.string.setup_overlay_title, R.string.setup_overlay_body, Action.OVERLAY),
        Step(R.drawable.ic_accessibility, R.string.setup_accessibility_title, R.string.setup_accessibility_body, Action.ACCESSIBILITY),
        Step(R.drawable.ic_volume, R.string.setup_voice_title, R.string.setup_voice_body, Action.TTS),
        Step(R.drawable.ic_shield, R.string.setup_finish_title, R.string.setup_finish_body, Action.FINISH)
    )

    private data class Step(val icon: Int, val title: Int, val body: Int, val action: Action)
    private enum class Action { NONE, MIC, OVERLAY, ACCESSIBILITY, TTS, FINISH }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.skipButton.setOnClickListener { advance() }
        binding.secondaryButton.setOnClickListener { if (step > 0) { step--; render() } }
        binding.primaryButton.setOnClickListener { onPrimary() }
        render()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun render() {
        val s = steps[step]
        binding.stepIcon.setImageResource(s.icon)
        binding.stepTitle.setText(s.title)
        binding.stepBody.setText(s.body)
        binding.stepLabel.text = getString(R.string.setup_title) + " · ${step + 1}/${steps.size}"
        binding.progressBar.progress = ((step + 1) * 100) / steps.size
        binding.secondaryButton.visibility = if (step > 0) View.VISIBLE else View.GONE
        binding.skipButton.visibility = if (step == steps.lastIndex) View.GONE else View.VISIBLE
        binding.primaryButton.setText(
            when (s.action) {
                Action.MIC, Action.OVERLAY, Action.ACCESSIBILITY -> R.string.grant
                Action.FINISH -> R.string.done
                else -> R.string.continue_label
            }
        )
        refresh()
    }

    private fun refresh() {
        val s = steps[step]
        val (show, text, color) = when (s.action) {
            Action.MIC -> Triple(true, if (Permissions.hasMic(this)) getString(R.string.granted) else getString(R.string.not_granted), R.color.brand_mint)
            Action.OVERLAY -> Triple(
                true,
                if (Permissions.canDrawOverlays(this)) getString(R.string.granted) else getString(R.string.not_granted),
                R.color.brand_mint
            )
            Action.ACCESSIBILITY -> Triple(
                true,
                if (Permissions.isAccessibilityEnabled(this)) getString(R.string.granted) else getString(R.string.not_granted),
                R.color.brand_mint
            )
            Action.TTS -> Triple(
                true,
                if (Prefs.ttsEnabled()) getString(R.string.granted) else getString(R.string.optional),
                R.color.brand_mint
            )
            Action.NONE, Action.FINISH -> Triple(false, "", R.color.brand_mint)
        }
        binding.stepStatus.visibility = if (show) View.VISIBLE else View.GONE
        if (show) binding.stepStatus.text = text
        if (s.action == Action.MIC || s.action == Action.OVERLAY || s.action == Action.ACCESSIBILITY) {
            val granted = text == getString(R.string.granted)
            binding.primaryButton.setText(if (granted) R.string.continue_label else R.string.grant)
        }
    }

    private fun onPrimary() {
        when (steps[step].action) {
            Action.NONE -> advance()
            Action.MIC -> {
                if (Permissions.hasMic(this)) advance()
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            Action.OVERLAY -> {
                if (Permissions.canDrawOverlays(this)) advance()
                else startActivity(Permissions.overlaySettingsIntent(this))
            }
            Action.ACCESSIBILITY -> {
                if (Permissions.isAccessibilityEnabled(this)) {
                    advance()
                } else {
                    if (Prefs.hasSeenAccessibilityDisclosure()) {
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
            }
            Action.TTS -> {
                Prefs.setTtsEnabled(!Prefs.ttsEnabled())
                advance()
            }
            Action.FINISH -> finishSetup()
        }
    }

    private fun advance() {
        if (step < steps.lastIndex) {
            step++
            render()
        } else {
            finishSetup()
        }
    }

    private fun finishSetup() {
        Prefs.setOnboardingDone(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Permissions.hasNotifications(this)) {
            notificationPermission.launch("android.permission.POST_NOTIFICATIONS")
        }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (step > 0) {
            step--
            render()
        } else {
            super.onBackPressed()
        }
    }
}
