package com.myaiphone.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myaiphone.R
import com.myaiphone.core.AppException
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.data.remote.SignUpOutcome
import com.myaiphone.databinding.ActivityRegisterBinding
import com.myaiphone.ui.main.MainActivity
import com.myaiphone.ui.setup.SetupActivity
import kotlinx.coroutines.launch

class RegisterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegisterBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.signUpButton.setOnClickListener { register() }
    }

    private fun register() {
        val name = binding.nameInput.text?.toString()?.trim().orEmpty()
        val email = binding.emailInput.text?.toString()?.trim().orEmpty()
        val password = binding.passwordInput.text?.toString().orEmpty()
        val confirm = binding.confirmInput.text?.toString().orEmpty()
        hideError()
        when {
            !email.contains("@") -> return showError(getString(R.string.error_email_required))
            password.length < 6 -> return showError(getString(R.string.error_password_short))
            password != confirm -> return showError(getString(R.string.error_password_mismatch))
        }

        setLoading(true)
        lifecycleScope.launch {
            try {
                when (val outcome = ServiceLocator.auth.signUp(email, password, name.ifBlank { null })) {
                    is SignUpOutcome.SignedIn -> {
                        Prefs.setLastEmail(email)
                        goNext()
                    }
                    is SignUpOutcome.VerificationRequired -> {
                        setLoading(false)
                        Prefs.setLastEmail(email)
                        MaterialAlertDialogBuilder(this@RegisterActivity)
                            .setTitle(R.string.check_email_verify_title)
                            .setMessage(getString(R.string.check_email_verify, outcome.email))
                            .setPositiveButton(R.string.ok) { _, _ -> finish() }
                            .show()
                    }
                }
            } catch (e: AppException) {
                setLoading(false)
                val raw = (e.error.detail ?: "") + " " + e.error.message
                val message = when {
                    raw.contains("already", true) || raw.contains("exists", true) ->
                        getString(R.string.error_user_exists)
                    else -> e.error.message.ifBlank { getString(R.string.error_generic) }
                }
                showError(message)
            } catch (t: Throwable) {
                setLoading(false)
                showError(getString(R.string.error_generic))
            }
        }
    }

    private fun goNext() {
        val next = if (Prefs.onboardingDone()) MainActivity::class.java else SetupActivity::class.java
        startActivity(Intent(this, next).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun setLoading(loading: Boolean) {
        binding.progress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.signUpButton.isEnabled = !loading
    }

    private fun showError(message: String) {
        binding.errorText.text = message
        binding.errorText.visibility = View.VISIBLE
    }

    private fun hideError() {
        binding.errorText.visibility = View.GONE
    }
}
