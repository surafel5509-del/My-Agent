package com.myaiphone.agent.plan

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Lifecycle of a single planned step. */
enum class StepStatus(val wire: String) {
    PENDING("pending"),
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    SKIPPED("skipped"),
    WAITING_APPROVAL("waiting_approval");

    companion object {
        fun fromWire(value: String?): StepStatus = entries.firstOrNull { it.wire == value } ?: PENDING
    }
}

/** Lifecycle of a whole task. */
enum class TaskStatus(val wire: String, val isTerminal: Boolean = false) {
    PLANNING("planning"),
    RUNNING("running"),
    WAITING_APPROVAL("waiting_approval"),
    PAUSED("paused"),
    COMPLETED("completed", true),
    PARTIAL("partial", true),
    FAILED("failed", true),
    CANCELLED("cancelled", true);

    companion object {
        fun fromWire(value: String?): TaskStatus = entries.firstOrNull { it.wire == value } ?: PLANNING
    }
}

/** Wire/domain form of one plan step (stored in `agent_tasks.plan` and `agent_task_steps`). */
@Serializable
data class PlanStepWire(
    val index: Int = 0,
    val title: String = "",
    val detail: String = "",
    @SerialName("tool_hint") val toolHint: String? = null,
    val status: String = StepStatus.PENDING.wire,
    val output: String? = null,
    val error: String? = null
)

data class PlanStep(
    val index: Int,
    val title: String,
    val detail: String = "",
    val toolHint: String? = null,
    val status: StepStatus = StepStatus.PENDING,
    val output: String? = null,
    val error: String? = null
) {
    fun toWire(): PlanStepWire = PlanStepWire(index, title, detail, toolHint, status.wire, output, error)

    fun withStatus(newStatus: StepStatus, output: String? = this.output, error: String? = this.error) =
        copy(status = newStatus, output = output, error = error)

    companion object {
        fun fromWire(wire: PlanStepWire) = PlanStep(
            index = wire.index,
            title = wire.title,
            detail = wire.detail,
            toolHint = wire.toolHint,
            status = StepStatus.fromWire(wire.status),
            output = wire.output,
            error = wire.error
        )
    }
}

data class AgentPlan(
    val objective: String,
    val steps: List<PlanStep>
) {
    fun toWire(): List<PlanStepWire> = steps.map { it.toWire() }

    /** Compact rendering used inside step prompts and reports. */
    fun render(): String = buildString {
        appendLine("Objective: $objective")
        steps.forEach { step ->
            append(if (step.status == StepStatus.COMPLETED) "  [x] " else "  [ ] ")
            append(step.index + 1).append(". ").append(step.title)
            if (step.detail.isNotBlank()) append(" — ").append(step.detail)
            appendLine()
        }
    }

    companion object {
        fun fromWire(objective: String, wires: List<PlanStepWire>): AgentPlan =
            AgentPlan(objective, wires.map { PlanStep.fromWire(it) })
    }
}

/** One task row (Supabase `agent_tasks`). Used as the domain model too. */
@Serializable
data class AgentTaskDto(
    val id: String = "",
    @SerialName("project_id") val projectId: String? = null,
    val objective: String = "",
    val plan: List<PlanStepWire> = emptyList(),
    val status: String = TaskStatus.PLANNING.wire,
    @SerialName("current_step") val currentStep: Int = 0,
    @SerialName("result_summary") val resultSummary: String? = null,
    val error: String? = null,
    val provider: String? = null,
    val model: String? = null,
    @SerialName("idempotency_key") val idempotencyKey: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null
) {
    val taskStatus: TaskStatus get() = TaskStatus.fromWire(status)
    val steps: List<PlanStep> get() = plan.map { PlanStep.fromWire(it) }
}

/** One execution log row (Supabase `agent_execution_logs`). Never contains secrets. */
@Serializable
data class ExecutionLogDto(
    val id: String? = null,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("step_index") val stepIndex: Int? = null,
    @SerialName("tool_name") val toolName: String? = null,
    val integration: String = "phone",
    val status: String = "started",
    val summary: String = "",
    @SerialName("duration_ms") val durationMs: Int? = null,
    @SerialName("created_at") val createdAt: String? = null
)

/** Row shape for `agent_approvals`. */
@Serializable
data class ApprovalDto(
    val id: String = "",
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("step_id") val stepId: String? = null,
    val level: Int = 2,
    @SerialName("tool_name") val toolName: String = "",
    val integration: String = "phone",
    val summary: String = "",
    @SerialName("arguments_preview") val argumentsPreview: Map<String, String> = emptyMap(),
    val target: String? = null,
    @SerialName("expected_result") val expectedResult: String? = null,
    val status: String = "pending",
    @SerialName("created_at") val createdAt: String? = null
)

/** Row shape for `connected_integrations` (the MCP URL is user-scoped data, not a secret). */
@Serializable
data class IntegrationDto(
    val provider: String = "",
    val status: String = "disconnected",
    @SerialName("account_label") val accountLabel: String? = null,
    @SerialName("mcp_url") val mcpUrl: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("last_checked_at") val lastCheckedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null
) {
    val isConnected: Boolean get() = status == "connected"
}

/** Row shape for `agent_memory`. */
@Serializable
data class MemoryDto(
    val id: String? = null,
    @SerialName("project_id") val projectId: String? = null,
    val kind: String = "note",
    val key: String = "",
    val value: String = "",
    val source: String = "user",
    @SerialName("created_at") val createdAt: String? = null
)
