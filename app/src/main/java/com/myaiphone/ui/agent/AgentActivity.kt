package com.myaiphone.ui.agent

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.myaiphone.R
import com.myaiphone.agent.AgentTaskRunner
import com.myaiphone.agent.plan.TaskStatus
import com.myaiphone.ai.Provider
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.databinding.ActivityAgentBinding
import com.myaiphone.integrations.Integration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Agent Mode: objective → plan → verified execution, with live activity, a real
 * approval card for level 2/3 actions, pause/resume/cancel, task history and the
 * GitHub/Gmail integration settings this build supports.
 */
class AgentActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAgentBinding
    private val runner: AgentTaskRunner get() = ServiceLocator.taskRunner
    private val stepAdapter = AgentStepAdapter()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAgentBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.stepsList.layoutManager = LinearLayoutManager(this)
        binding.stepsList.adapter = stepAdapter

        binding.planRunButton.setOnClickListener { startTask() }
        binding.resumeLastButton.setOnClickListener { resumeLast() }
        binding.pauseButton.setOnClickListener { runner.pause() }
        binding.resumeButton.setOnClickListener { runner.resume() }
        binding.cancelButton.setOnClickListener { confirmCancel() }
        binding.approveButton.setOnClickListener { runner.approve() }
        binding.rejectButton.setOnClickListener { runner.reject() }

        binding.githubButton.setOnClickListener { toggleIntegration(Integration.GITHUB) }
        binding.gmailButton.setOnClickListener { toggleIntegration(Integration.GMAIL) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                runner.state.collect { render(it) }
            }
        }
        runner.refreshHistory()
    }

    private fun startTask() {
        val objective = binding.objectiveInput.text?.toString()?.trim().orEmpty()
        if (objective.isEmpty()) {
            binding.objectiveInput.error = getString(R.string.agent_objective_required)
            return
        }
        if (!ServiceLocator.config.isConfigured) {
            toast(getString(R.string.agent_sign_in_required))
            return
        }
        if (ServiceLocator.auth.currentSession() == null) {
            toast(getString(R.string.agent_sign_in_required))
            return
        }
        val provider = Provider.current()
        val modelId = Prefs.modelId() ?: Prefs.freeModelId(provider.id)
        if (modelId.isNullOrBlank()) {
            toast(getString(R.string.agent_choose_model_first))
            return
        }
        val language = if (Prefs.appLanguage() == com.myaiphone.core.AppLanguage.AMHARIC) "am" else "auto"
        runner.start(
            objective = objective,
            config = com.myaiphone.agent.AgentConfig(
                provider = provider,
                model = modelId,
                toolsEnabled = Prefs.toolsEnabled(),
                language = language
            ),
            language = language
        )
    }

    private fun resumeLast() {
        val provider = Provider.current()
        val modelId = Prefs.modelId() ?: Prefs.freeModelId(provider.id)
        if (modelId.isNullOrBlank()) {
            toast(getString(R.string.agent_choose_model_first))
            return
        }
        runner.resumeLastTask(
            com.myaiphone.agent.AgentConfig(
                provider = provider,
                model = modelId,
                toolsEnabled = Prefs.toolsEnabled()
            )
        )
    }

    private fun confirmCancel() {
        if (!runner.state.value.busy) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.agent_cancel)
            .setMessage(R.string.agent_cancel_body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.agent_cancel) { _, _ -> runner.cancel() }
            .show()
    }

    // ---- integrations ------------------------------------------------------

    private fun toggleIntegration(integration: Integration) {
        val row = runner.state.value.integrations.firstOrNull { it.provider == integration.provider }
        if (row?.isConnected == true) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        ServiceLocator.agentRepo.disconnect(integration.provider)
                        true
                    }.getOrDefault(false)
                }
                toast(
                    if (ok) getString(R.string.agent_disconnected_toast, integration.label)
                    else getString(R.string.agent_integration_error)
                )
                runner.refreshHistory()
            }
            return
        }
        showConnectDialog(integration)
    }

    private fun showConnectDialog(integration: Integration) {
        val input = TextInputEditText(this).apply {
            hint = getString(R.string.agent_mcp_url_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(48, 32, 48, 8)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.agent_connect_title, integration.label))
            .setMessage(R.string.agent_mcp_url_body)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.agent_connect) { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                val error = validateMcpUrl(url)
                if (error != null) {
                    toast(error)
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            ServiceLocator.agentRepo.saveIntegration(
                                provider = integration.provider,
                                status = "connected",
                                accountLabel = integration.label,
                                mcpUrl = url
                            )
                            // Prove the URL actually works before claiming success.
                            ServiceLocator.mcpClient.listTools(integration, url)
                        }
                    }
                    saved.onSuccess { tools ->
                        toast(getString(R.string.agent_connected_toast, integration.label, tools.size))
                        runner.refreshHistory()
                    }.onFailure { failure ->
                        withContext(Dispatchers.IO) {
                            runCatching {
                                ServiceLocator.agentRepo.saveIntegration(
                                    provider = integration.provider,
                                    status = "error",
                                    accountLabel = integration.label,
                                    mcpUrl = url,
                                    error = failure.message
                                )
                            }
                        }
                        toast(failure.message ?: getString(R.string.agent_integration_error))
                        runner.refreshHistory()
                    }
                }
            }
            .show()
    }

    private fun validateMcpUrl(url: String): String? = when {
        url.isBlank() -> getString(R.string.agent_mcp_url_invalid)
        !url.startsWith("https://") -> getString(R.string.agent_mcp_url_invalid)
        url.length > 2048 -> getString(R.string.agent_mcp_url_invalid)
        else -> null
    }

    // ---- rendering ---------------------------------------------------------

    private fun render(state: AgentTaskRunner.State) {
        stepAdapter.submit(state.steps)
        val total = state.steps.size
        val done = state.steps.count { it.status == com.myaiphone.agent.plan.StepStatus.COMPLETED }
        binding.progressBar.progress = if (total == 0) 0 else (done * 100) / total

        binding.statusText.text = statusLabel(state, done, total)
        binding.pauseButton.isEnabled = state.busy && !state.paused
        binding.resumeButton.isEnabled = state.busy && state.paused
        binding.cancelButton.isEnabled = state.busy
        binding.planRunButton.isEnabled = !state.busy
        binding.resumeLastButton.isEnabled = !state.busy

        val approval = state.pendingApproval
        if (approval == null) {
            binding.approvalCard.visibility = View.GONE
        } else {
            binding.approvalCard.visibility = View.VISIBLE
            binding.approvalSummary.text = getString(
                R.string.agent_approval_body,
                approval.integration,
                approval.tool,
                approval.level.level
            ) + "\n" + approval.summary
            binding.approvalTarget.text = approval.expected ?: approval.target.orEmpty()
        }

        binding.activityText.text = if (state.activity.isEmpty()) {
            getString(R.string.agent_activity_empty)
        } else {
            state.activity.takeLast(24).joinToString("\n") { line ->
                "${timeFormat.format(Date(line.at))}  ${prefix(line.level)} ${line.text}"
            }
        }

        binding.historyText.text = if (state.history.isEmpty()) {
            getString(R.string.agent_history_empty)
        } else {
            state.history.take(8).joinToString("\n") { task ->
                "• ${task.taskStatus.wire} · ${task.objective.take(70)}"
            }
        }

        renderIntegration(state, Integration.GITHUB, binding.githubStatus, binding.githubButton)
        renderIntegration(state, Integration.GMAIL, binding.gmailStatus, binding.gmailButton)
    }

    private fun renderIntegration(
        state: AgentTaskRunner.State,
        integration: Integration,
        statusView: android.widget.TextView,
        button: android.widget.Button
    ) {
        val row = state.integrations.firstOrNull { it.provider == integration.provider }
        when {
            row?.isConnected == true -> {
                statusView.text = getString(R.string.agent_connected)
                statusView.setTextColor(getColor(R.color.brand_mint))
                button.setText(R.string.agent_disconnect)
            }
            row?.status == "error" -> {
                statusView.text = getString(R.string.agent_error_state)
                statusView.setTextColor(getColor(R.color.brand_red))
                button.setText(R.string.agent_reconnect)
            }
            else -> {
                statusView.text = getString(R.string.agent_disconnected)
                statusView.setTextColor(getColor(R.color.dark_text_muted))
                button.setText(R.string.agent_connect)
            }
        }
    }

    private fun statusLabel(state: AgentTaskRunner.State, done: Int, total: Int): String = when {
        state.status == TaskStatus.WAITING_APPROVAL -> getString(R.string.agent_status_approval)
        state.paused -> getString(R.string.agent_status_paused)
        state.status == TaskStatus.PLANNING && state.busy -> getString(R.string.agent_status_planning)
        state.busy -> getString(R.string.agent_status_running, done, total)
        state.status == TaskStatus.COMPLETED -> getString(R.string.agent_status_completed, done, total)
        state.status == TaskStatus.PARTIAL -> getString(R.string.agent_status_partial, done, total)
        state.status == TaskStatus.FAILED -> getString(R.string.agent_status_failed)
        state.status == TaskStatus.CANCELLED -> getString(R.string.agent_status_cancelled)
        total > 0 -> getString(R.string.agent_status_stopped, done, total)
        else -> getString(R.string.agent_status_idle)
    }

    private fun prefix(level: AgentTaskRunner.ActivityLevel): String = when (level) {
        AgentTaskRunner.ActivityLevel.INFO -> "·"
        AgentTaskRunner.ActivityLevel.ACTION -> "▶"
        AgentTaskRunner.ActivityLevel.SUCCESS -> "✓"
        AgentTaskRunner.ActivityLevel.ERROR -> "✕"
        AgentTaskRunner.ActivityLevel.APPROVAL -> "!"
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
