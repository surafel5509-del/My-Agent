package com.myaiphone.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.myaiphone.R
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.databinding.ActivityLoginBinding
import com.myaiphone.ui.main.MainActivity
import com.myaiphone.ui.setup.SetupActivity
import com.myaiphone.util.UiUtils
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (!ServiceLocator.config.isConfigured) {
            showError(getString(R.string.error_no_backend))
        }

        Prefs.lastEmail()?.let { binding.emailInput.setText(it) }

        binding.signInButton.setOnClickListener { signIn() }
        binding.createAccountButton.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
        binding.offlineButton.setOnClickListener {
            startActivity(
                Intent(
                    this,
                    com.myaiphone.ui.ondevice.OnDeviceActivity::class.java
                )
            )
        }
        binding.forgotButton.setOnClickListener {
            startActivity(Intent(this, ForgotPasswordActivity::class.java))
        }
        binding.passwordInput.setOnEditorActionListener { _, _, _ ->
            signIn()
            true
        }
    }

    override fun onStart() {
        super.onStart()
        val session = ServiceLocator.auth.currentSession()
        if (session != null && !session.isExpired()) {
            // Verify in the background: an expired or revoked token must not trap the user.
            lifecycleScope.launch {
                val user = ServiceLocator.auth.user()
                if (user != null) goNext() else setLoading(false)
            }
        }
    }

    private fun signIn() {
        val email = binding.emailInput.text?.toString()?.trim().orEmpty()
        val password = binding.passwordInput.text?.toString().orEmpty()
        hideError()
        when {
            !email.contains("@") -> return showError(getString(R.string.error_email_required))
            password.length < 6 -> return showError(getString(R.string.error_password_short))
        }
        setLoading(true)
        lifecycleScope.launch {
            try {
                ServiceLocator.auth.signIn(email, password)
                Prefs.setLastEmail(email)
                val user = ServiceLocator.auth.user()
                if (user != null && user.emailConfirmedAt == null) {
                    setLoading(false)
                    showError(getString(R.string.error_email_verification))
                    return@launch
                }
                goNext()
            } catch (e: AppException) {
                setLoading(false)
                val raw = (e.error.detail ?: "") + " " + e.error.message
                val message = when {
                    raw.contains("Email not confirmed", true) -> getString(R.string.error_email_verification)
                    raw.contains("Invalid login", true) || raw.contains("invalid_grant", true) ->
                        getString(R.string.error_invalid_credentials)
                    e.error.kind == ErrorKind.NETWORK -> getString(R.string.error_network)
                    e.error.kind == ErrorKind.CONFIG -> getString(R.string.error_no_backend)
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
        binding.signInButton.isEnabled = !loading
        binding.signInButton.text = if (loading) getString(R.string.loading) else getString(R.string.sign_in)
    }

    private fun showError(message: String) {
        binding.errorText.text = message
        binding.errorText.visibility = View.VISIBLE
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private fun hideError() {
        binding.errorText.visibility = View.GONE
    }
}
