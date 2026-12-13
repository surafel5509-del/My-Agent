package com.myaiphone.ui.auth

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.myaiphone.R
import com.myaiphone.core.AppException
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.databinding.ActivityForgotPasswordBinding
import kotlinx.coroutines.launch

class ForgotPasswordActivity : AppCompatActivity() {

    private lateinit var binding: ActivityForgotPasswordBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityForgotPasswordBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        Prefs.lastEmail()?.let { binding.emailInput.setText(it) }
        binding.sendButton.setOnClickListener { sendReset() }
    }

    private fun sendReset() {
        val email = binding.emailInput.text?.toString()?.trim().orEmpty()
        binding.errorText.visibility = View.GONE
        if (!email.contains("@")) {
            binding.errorText.text = getString(R.string.error_email_required)
            binding.errorText.visibility = View.VISIBLE
            return
        }
        binding.progress.visibility = View.VISIBLE
        binding.sendButton.isEnabled = false
        lifecycleScope.launch {
            try {
                ServiceLocator.auth.recover(email)
                binding.progress.visibility = View.GONE
                binding.sendButton.isEnabled = true
                binding.infoText.text = getString(R.string.check_email_reset, email)
                binding.infoText.visibility = View.VISIBLE
                binding.sendButton.text = getString(R.string.done)
                binding.sendButton.setOnClickListener { finish() }
            } catch (e: AppException) {
                binding.progress.visibility = View.GONE
                binding.sendButton.isEnabled = true
                binding.errorText.text = e.error.message.ifBlank { getString(R.string.error_generic) }
                binding.errorText.visibility = View.VISIBLE
            } catch (t: Throwable) {
                binding.progress.visibility = View.GONE
                binding.sendButton.isEnabled = true
                binding.errorText.text = getString(R.string.error_generic)
                binding.errorText.visibility = View.VISIBLE
            }
        }
    }
}
