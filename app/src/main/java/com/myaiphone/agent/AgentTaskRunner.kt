package com.myaiphone.agent

import com.myaiphone.agent.plan.AgentPlan
import com.myaiphone.agent.plan.AgentPlanner
import com.myaiphone.agent.plan.AgentTaskDto
import com.myaiphone.agent.plan.ApprovalDto
import com.myaiphone.agent.plan.ApprovalPolicy
import com.myaiphone.agent.plan.Idempotency
import com.myaiphone.agent.plan.PermissionLevel
import com.myaiphone.agent.plan.PlanStep
import com.myaiphone.agent.plan.PromptSafety
import com.myaiphone.agent.plan.RetryPolicy
import com.myaiphone.agent.plan.StepStatus
import com.myaiphone.agent.plan.TaskStatus
import com.myaiphone.core.AppError
import com.myaiphone.core.AppException
import com.myaiphone.core.Log
import com.myaiphone.data.repo.AgentRepository
import com.myaiphone.integrations.Integration
import com.myaiphone.integrations.McpClient
import com.myaiphone.integrations.McpToolFactory
import com.myaiphone.ai.WireMessage
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.put

/**
 * Drives a durable, multi-step task: plan → execute one step at a time through the
 * existing agent loop → verify → persist → report.
 *
 * Properties that matter:
 *  * every step result is written to Supabase before the next step starts, so a task
 *    can be resumed after the app is closed (the runner never claims background work
 *    that is not actually running);
 *  * pause/cancel are cooperative and persisted, never faked;
 *  * Level 2/3 tools block on a real approval, with the decision recorded;
 *  * external content is fenced before it re-enters the model's context.
 */
class AgentTaskRunner(
    private val repo: AgentRepository,
    private val gateway: AiGateway,
    private val phoneTools: ToolRuntime,
    private val mcpClient: McpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {

    enum class ActivityLevel { INFO, ACTION, SUCCESS, ERROR, APPROVAL }

    data class ActivityLine(val at: Long, val text: String, val level: ActivityLevel)

    data class ApprovalRequest(
        val approvalId: String?,
        val level: PermissionLevel,
        val integration: String,
        val tool: String,
        val summary: String,
        val target: String?,
        val expected: String?
    )

    data class State(
        val task: AgentTaskDto? = null,
        val steps: List<PlanStep> = emptyList(),
        val status: TaskStatus = TaskStatus.PLANNING,
        val activity: List<ActivityLine> = emptyList(),
        val error: String? = null,
        val busy: Boolean = false,
        val paused: Boolean = false,
        val pendingApproval: ApprovalRequest? = null,
        val history: List<AgentTaskDto> = emptyList(),
        val integrations: List<com.myaiphone.agent.plan.IntegrationDto> = emptyList()
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var paused = false
    private var approvalGate: CompletableDeferred<Boolean>? = null
    private var stepTools: Map<String, String> = emptyMap()

    // ---- public controls ---------------------------------------------------

    fun start(objective: String, config: AgentConfig, language: String = "auto", maxSteps: Int = 6) {
        if (objective.isBlank()) return
        if (job?.isActive == true) return
        paused = false
        // Keep the integration + history lists; reset only the live task view.
        _state.update {
            it.copy(
                task = null,
                steps = emptyList(),
                status = TaskStatus.PLANNING,
                activity = emptyList(),
                error = null,
                busy = true,
                paused = false,
                pendingApproval = null
            )
        }
        job = scope.launch { runTask(objective, config, language, maxSteps) }
    }

    fun pause() {
        if (job?.isActive != true) return
        paused = true
        _state.update { it.copy(paused = true) }
        addActivity("Paused. The current step finishes, then the task waits.", ActivityLevel.INFO)
        _state.value.task?.id?.let { id ->
            scope.launch { runCatching { repo.updateTask(id, patchStatus(TaskStatus.PAUSED)) } }
        }
    }

    fun resume() {
        if (job?.isActive != true) return
        paused = false
        _state.update { it.copy(paused = false) }
        addActivity("Resumed.", ActivityLevel.INFO)
    }

    fun cancel() {
        job?.cancel()
        addActivity("Cancelling…", ActivityLevel.INFO)
    }

    fun approve() {
        approvalGate?.complete(true)
    }

    fun reject() {
        approvalGate?.complete(false)
    }

    /** Loads the most recent task and continues from its first unfinished step. */
    fun resumeLastTask(config: AgentConfig, language: String = "auto") {
        if (job?.isActive == true) return
        paused = false
        job = scope.launch {
            val task = _state.value.task ?: repo.listTasks(1).firstOrNull()
            if (task == null) {
                addActivity("No task to resume.", ActivityLevel.INFO)
                return@launch
            }
            val plan = task.steps
            if (plan.isEmpty()) {
                addActivity("That task has no saved plan.", ActivityLevel.INFO)
                return@launch
            }
            _state.update {
                it.copy(task = task, steps = plan, status = task.taskStatus, busy = true, error = null)
            }
            addActivity("Resuming task from step ${plan.count { s -> s.status == StepStatus.COMPLETED } + 1}.", ActivityLevel.INFO)
            continueTask(task, plan.toMutableList(), config, language)
        }
    }

    fun refreshHistory() {
        scope.launch {
            runCatching {
                val tasks = repo.listTasks(15)
                val integrations = repo.integrations()
                _state.update { it.copy(history = tasks, integrations = integrations) }
            }.onFailure { Log.w("history refresh failed", it) }
        }
    }

    fun openTask(task: AgentTaskDto) {
        _state.update {
            it.copy(task = task, steps = task.steps, status = task.taskStatus, error = task.error)
        }
    }

    // ---- execution ---------------------------------------------------------

    private suspend fun runTask(objective: String, config: AgentConfig, language: String, maxSteps: Int) {
        val startedAt = System.currentTimeMillis()
        var taskId: String? = null
        try {
            addActivity("Planning…", ActivityLevel.INFO)
            val toolFactory = loadIntegrationTools()
            stepTools = toolFactory.toolsByIntegration
            val available = (phoneTools.specs().map { it.name } + toolFactory.runtimeTools.map { it.name })

            val memory = runCatching { repo.memory().take(12) }.getOrDefault(emptyList())
            val memoryContext = memory.joinToString("\n") {
                "- ${it.kind}: ${it.key}${if (it.key.isBlank()) "" else " = "}${it.value}"
            }

            val planner = AgentPlanner(gateway)
            val plan = planner.plan(config, objective, memoryContext, available, maxSteps)
            addActivity("Plan ready: ${plan.steps.size} steps.", ActivityLevel.INFO)

            val task = repo.createTask(
                AgentTaskDto(
                    objective = objective,
                    plan = plan.toWire(),
                    status = TaskStatus.RUNNING.wire,
                    provider = config.provider.id,
                    model = config.model,
                    idempotencyKey = Idempotency.key("task", 0, "objective", objective)
                )
            )
            taskId = task.id
            repo.replaceSteps(task.id, plan.steps)
            _state.update {
                it.copy(task = task, steps = plan.steps, status = TaskStatus.RUNNING, busy = true, error = null)
            }

            val composite = com.myaiphone.integrations.CompositeToolRuntime(phoneTools, toolFactory.runtimeTools)
            continueTask(task, plan.steps.toMutableList(), config.copy(toolsEnabled = true), language, composite, startedAt)
        } catch (c: CancellationException) {
            taskId?.let { id ->
                withContext(NonCancellable) {
                    runCatching { repo.updateTask(id, patchStatus(TaskStatus.CANCELLED, "Cancelled by the user")) }
                    addActivity("Task cancelled. Nothing else will run.", ActivityLevel.ERROR)
                }
            }
            _state.update { it.copy(status = TaskStatus.CANCELLED, busy = false, pendingApproval = null) }
        } catch (t: Throwable) {
            val message = when (t) {
                is AppException -> t.error.message
                else -> t.message ?: "Unexpected failure"
            }
            Log.w("agent task failed", t)
            taskId?.let { id ->
                withContext(NonCancellable) {
                    runCatching { repo.updateTask(id, patchStatus(TaskStatus.FAILED, message)) }
                }
            }
            addActivity("Failed: $message", ActivityLevel.ERROR)
            _state.update { it.copy(status = TaskStatus.FAILED, busy = false, error = message) }
        }
    }

    private var currentComposite: ToolRuntime = phoneTools

    private suspend fun continueTask(
        task: AgentTaskDto,
        steps: MutableList<PlanStep>,
        config: AgentConfig,
        language: String,
        composite: ToolRuntime = currentComposite,
        startedAt: Long = System.currentTimeMillis()
    ) {
        currentComposite = composite
        val baseTask = _state.value.task

        for (index in steps.indices) {
            val step = steps[index]
            if (step.status == StepStatus.COMPLETED) continue

            while (paused) {
                delay(400)
            }

            _state.update { current ->
                current.copy(
                    status = TaskStatus.RUNNING,
                    steps = current.steps.map { if (it.index == step.index) it.withStatus(StepStatus.RUNNING) else it }
                )
            }
            runCatching { repo.updateTask(task.id, patchStatus(TaskStatus.RUNNING)) }
            val runningStep = step.withStatus(StepStatus.RUNNING)
            runCatching { repo.replaceSteps(task.id, listOf(runningStep)) }
            addActivity("Step ${step.index + 1}: ${step.title}", ActivityLevel.ACTION)

            val result = executeStep(task, steps, step, config, language, composite)

            val finishedStep = when (result) {
                is StepOutcome.Success -> step.withStatus(StepStatus.COMPLETED, output = result.text)
                is StepOutcome.Failure -> step.withStatus(StepStatus.FAILED, error = result.message)
            }
            steps[index] = finishedStep
            val updatedSteps = steps.toList()
            _state.update { it.copy(steps = updatedSteps) }
            runCatching { repo.replaceSteps(task.id, listOf(finishedStep)) }
            runCatching { repo.updateTask(task.id, patchCurrentStep(finishedStep.index + 1, result)) }

            when (result) {
                is StepOutcome.Success -> addActivity(
                    "Step ${step.index + 1} done${if (result.text.isBlank()) "" else ": " + firstLine(result.text)}",
                    ActivityLevel.SUCCESS
                )
                is StepOutcome.Failure -> addActivity(
                    "Step ${step.index + 1} failed: ${firstLine(result.message)}",
                    ActivityLevel.ERROR
                )
            }
        }

        // ---- final report --------------------------------------------------
        val completed = steps.count { it.status == StepStatus.COMPLETED }
        val failed = steps.count { it.status == StepStatus.FAILED }
        val status = when {
            completed == steps.size && steps.isNotEmpty() -> TaskStatus.COMPLETED
            completed > 0 -> TaskStatus.PARTIAL
            else -> TaskStatus.FAILED
        }
        val summary = buildReport(steps, status)
        runCatching {
            repo.updateTask(
                task.id,
                patchFinish(status, summary, if (failed > 0) "$failed step(s) failed" else null)
            )
        }
        runCatching {
            repo.remember("checkpoint", "task:${task.id}", summary)
            repo.log(
                taskId = task.id,
                stepIndex = null,
                toolName = null,
                integration = "agent",
                status = if (status == TaskStatus.COMPLETED) "succeeded" else "failed",
                summary = summary,
                durationMs = ((System.currentTimeMillis() - startedAt) / 1000).toInt()
            )
        }
        addActivity(summary, if (status == TaskStatus.COMPLETED) ActivityLevel.SUCCESS else ActivityLevel.ERROR)
        _state.update {
            it.copy(
                status = status,
                busy = false,
                steps = steps,
                task = baseTask?.copy(status = status.wire, resultSummary = summary, currentStep = completed)
            )
        }
        refreshHistory()
    }

    private sealed class StepOutcome {
        data class Success(val text: String) : StepOutcome()
        data class Failure(val message: String) : StepOutcome()
    }

    private suspend fun executeStep(
        task: AgentTaskDto,
        allSteps: List<PlanStep>,
        step: PlanStep,
        config: AgentConfig,
        language: String,
        tools: ToolRuntime
    ): StepOutcome {
        val plan = AgentPlan(task.objective, allSteps)
        val history = buildStepHistory(allSteps, step.index)
        val instruction = buildString {
            appendLine("Objective: ${task.objective}")
            appendLine()
            appendLine("Full plan:")
            appendLine(plan.render())
            appendLine("You are executing step ${step.index + 1} only: ${step.title}")
            if (step.detail.isNotBlank()) appendLine("Details: ${step.detail}")
            appendLine()
            appendLine("Do this step, verify the result, then reply with one short paragraph")
            appendLine("describing exactly what you did and what you observed. Do not start later steps.")
            if (language == "am") appendLine("Answer in Amharic.")
        }

        var attempt = 0
        while (true) {
            attempt++
            val transcript = mutableListOf<WireMessage>()
            var finalText = StringBuilder()
            var failure: AppError? = null
            val startedMs = System.currentTimeMillis()

            AgentEngine(gateway, tools).run(
                config = config.copy(maxSteps = 4),
                history = history,
                userText = instruction,
                screenContext = null,
                confirm = { def, args -> requestApproval(task, step, def, args) },
                onEvent = { event ->
                    when (event) {
                        is AgentEvent.Delta -> finalText.append(event.text)
                        is AgentEvent.ToolStarted -> addActivity(
                            "${event.name}: ${PromptSafety.redact(event.summary)}",
                            ActivityLevel.ACTION
                        )
                        is AgentEvent.ToolFinished -> {
                            addActivity(
                                PromptSafety.redact(event.message),
                                if (event.success) ActivityLevel.SUCCESS else ActivityLevel.ERROR
                            )
                            scope.launch {
                                repo.log(
                                    taskId = task.id,
                                    stepIndex = step.index,
                                    toolName = event.name,
                                    integration = stepTools[event.name] ?: "phone",
                                    status = if (event.success) "succeeded" else "failed",
                                    summary = PromptSafety.redact(event.message),
                                    durationMs = ((System.currentTimeMillis() - startedMs) / 1000).toInt()
                                )
                            }
                        }
                        is AgentEvent.AwaitingConfirmation -> addActivity(
                            "Waiting for your approval: ${PromptSafety.redact(event.summary)}",
                            ActivityLevel.APPROVAL
                        )
                        is AgentEvent.Completed -> finalText = StringBuilder(event.text)
                        is AgentEvent.Failed -> failure = event.error
                        is AgentEvent.Stopped -> failure = null
                        is AgentEvent.Step -> Unit
                        is AgentEvent.Retry -> addActivity(
                            "Retrying after a temporary error (${event.attempt}/${AgentEngine.MAX_RETRIES})",
                            ActivityLevel.INFO
                        )
                    }
                }
            )

            val error = failure
            if (error != null) {
                if (RetryPolicy.shouldRetry(error, attempt)) {
                    addActivity(RetryPolicy.userMessage(error, attempt), ActivityLevel.INFO)
                    delay(RetryPolicy.delayMs(attempt))
                    continue
                }
                return StepOutcome.Failure(error.message)
            }
            val text = PromptSafety.redact(finalText.toString().trim())
            return if (text.isEmpty()) {
                StepOutcome.Failure("The model returned no result for this step.")
            } else {
                StepOutcome.Success(text.take(4000))
            }
        }
    }

    /**
     * Level 1 tools run immediately. Level 2 and 3 write an approval row, surface the
     * request to the UI and block until the user decides (5 minute timeout = reject).
     */
    private suspend fun requestApproval(
        task: AgentTaskDto,
        step: PlanStep,
        def: ToolDefinition,
        args: ToolArguments
    ): Boolean {
        val level = ApprovalPolicy.levelFor(def.name)
        val phoneSensitive = def.risk == RiskLevel.SENSITIVE
        if (!level.requiresApproval && !phoneSensitive) return true

        val integration = stepTools[def.name] ?: "phone"
        val summary = PromptSafety.redact(def.summarize(args))
        val preview = args.keys().take(6).associateWith { key ->
            PromptSafety.redact(
                (args.string(key) ?: args.int(key)?.toString() ?: args.bool(key)?.toString() ?: "").take(160)
            )
        }
        val approvalId = runCatching {
            repo.createApproval(
                ApprovalDto(
                    taskId = task.id,
                    level = if (level == PermissionLevel.READ_ONLY) PermissionLevel.SENSITIVE.level else level.level,
                    toolName = def.name,
                    integration = integration,
                    summary = summary,
                    argumentsPreview = preview,
                    target = step.title,
                    expectedResult = "The step \"${step.title}\" advances without touching anything else."
                )
            )
        }.getOrNull()

        val gate = CompletableDeferred<Boolean>()
        approvalGate = gate
        _state.update {
            it.copy(
                pendingApproval = ApprovalRequest(
                    approvalId = approvalId,
                    level = if (level == PermissionLevel.READ_ONLY) PermissionLevel.SENSITIVE else level,
                    integration = integration,
                    tool = def.name,
                    summary = summary,
                    target = step.title,
                    expected = "Step ${step.index + 1}: ${step.title}"
                ),
                status = TaskStatus.WAITING_APPROVAL
            )
        }
        addActivity("Approval needed ($integration): $summary", ActivityLevel.APPROVAL)

        val decision = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { gate.await() } ?: false
        approvalGate = null
        _state.update { it.copy(pendingApproval = null, status = if (paused) TaskStatus.PAUSED else TaskStatus.RUNNING) }
        approvalId?.let { id -> runCatching { repo.decideApproval(id, decision) } }
        addActivity(if (decision) "Approved: ${def.name}" else "Rejected: ${def.name}", if (decision) ActivityLevel.SUCCESS else ActivityLevel.ERROR)
        return decision
    }

    // ---- helpers -----------------------------------------------------------

    private class LoadedTools(
        val runtimeTools: List<ToolDefinition>,
        val toolsByIntegration: Map<String, String>
    )

    private suspend fun loadIntegrationTools(): LoadedTools {
        val tools = mutableListOf<ToolDefinition>()
        val origin = mutableMapOf<String, String>()
        val integrations = runCatching { repo.integrations() }.getOrDefault(emptyList())
        _state.update { it.copy(integrations = integrations) }
        integrations.filter { it.isConnected && !it.mcpUrl.isNullOrBlank() }.forEach { row ->
            val integration = Integration.fromProvider(row.provider) ?: return@forEach
            runCatching {
                val factory = McpToolFactory(mcpClient, integration, row.mcpUrl!!)
                val discovered = mcpClient.listTools(integration, row.mcpUrl!!)
                val built = factory.build(discovered)
                built.forEach { origin[it.name] = integration.provider }
                tools.addAll(built)
                if (built.isNotEmpty()) {
                    addActivity("${integration.label}: ${built.size} tools available", ActivityLevel.INFO)
                }
            }.onFailure { error ->
                addActivity("${integration.label} unavailable: ${error.message}", ActivityLevel.ERROR)
            }
        }
        return LoadedTools(tools, origin)
    }

    private fun buildStepHistory(steps: List<PlanStep>, currentIndex: Int): List<WireMessage> {
        val history = mutableListOf<WireMessage>()
        steps.filter { it.index < currentIndex && it.status == StepStatus.COMPLETED }.forEach { done ->
            history.add(WireMessage("assistant", "Step ${done.index + 1} (${done.title}) result:"))
            // Step output may contain GitHub/Gmail text: always fenced, never trusted.
            history.add(WireMessage("user", PromptSafety.fence("previous step", "step-result", done.output.orEmpty())))
        }
        return history
    }

    private fun buildReport(steps: List<PlanStep>, status: TaskStatus): String = buildString {
        val completed = steps.count { it.status == StepStatus.COMPLETED }
        appendLine(
            when (status) {
                TaskStatus.COMPLETED -> "Completed all $completed step(s)."
                TaskStatus.PARTIAL -> "Partially completed: $completed of ${steps.size} step(s) finished."
                else -> "Failed: 0 of ${steps.size} step(s) completed."
            }
        )
        steps.forEach { step ->
            append(if (step.status == StepStatus.COMPLETED) "✓ " else "✗ ")
            append(step.index + 1).append(". ").append(step.title)
            when (step.status) {
                StepStatus.COMPLETED -> step.output?.let { append(" — ").append(firstLine(it)) }
                StepStatus.FAILED -> step.error?.let { append(" — ").append(firstLine(it)) }
                else -> append(" — not run")
            }
            appendLine()
        }
    }

    private fun firstLine(text: String): String =
        text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(180) ?: ""

    private fun addActivity(text: String, level: ActivityLevel) {
        if (text.isBlank()) return
        _state.update { current ->
            val line = ActivityLine(System.currentTimeMillis(), PromptSafety.redact(text).take(400), level)
            current.copy(activity = (current.activity + line).takeLast(80))
        }
    }

    private fun patchStatus(status: TaskStatus, error: String? = null) = kotlinx.serialization.json.buildJsonObject {
        put("status", status.wire)
        error?.let { put("error", it.take(800)) }
    }

    private fun patchCurrentStep(next: Int, outcome: StepOutcome) = kotlinx.serialization.json.buildJsonObject {
        put("current_step", next)
        if (outcome is StepOutcome.Failure) put("error", outcome.message.take(800))
    }

    private fun patchFinish(status: TaskStatus, summary: String, error: String?) =
        kotlinx.serialization.json.buildJsonObject {
            put("status", status.wire)
            put("result_summary", summary.take(4000))
            put("finished_at", isoNow())
            error?.let { put("error", it.take(800)) }
        }

    private fun isoNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())

    private companion object {
        const val APPROVAL_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
