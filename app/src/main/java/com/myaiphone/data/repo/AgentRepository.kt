package com.myaiphone.data.repo

import com.myaiphone.agent.plan.AgentTaskDto
import com.myaiphone.agent.plan.ApprovalDto
import com.myaiphone.agent.plan.ExecutionLogDto
import com.myaiphone.agent.plan.IntegrationDto
import com.myaiphone.agent.plan.MemoryDto
import com.myaiphone.agent.plan.PlanStep
import com.myaiphone.core.AppError
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import com.myaiphone.data.remote.Http
import com.myaiphone.data.remote.SupabaseAuth
import com.myaiphone.data.remote.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Supabase persistence for agent tasks, steps, approvals, execution logs, memory and
 * integration status. Every table is protected by RLS keyed on `auth.uid()`, and the
 * client only ever sends its own user id.
 */
class AgentRepository(
    private val config: SupabaseConfig,
    private val auth: SupabaseAuth
) {

    private val userId: String?
        get() = auth.currentSession()?.userId

    // ---- tasks -------------------------------------------------------------

    suspend fun createTask(dto: AgentTaskDto): AgentTaskDto {
        val owner = requireUser()
        val payload = Http.json.encodeToString(AgentTaskDto.serializer(), dto).let { raw ->
            // Inject the owner id without needing it in the transport DTO.
            val obj = Http.json.parseToJsonElement(raw) as JsonObject
            buildJsonObject {
                // Server-generated columns must be absent, not blank, on insert.
                obj.forEach { (key, value) ->
                    if (key !in setOf("id", "created_at", "updated_at", "started_at", "finished_at")) {
                        put(key, value)
                    }
                }
                put("user_id", owner)
            }
        }
        val body = try {
            request("POST", "agent_tasks", payload.toString(), prefer = "return=representation")
        } catch (e: AppException) {
            // The unique (user_id, idempotency_key) constraint means a retried task must
            // return the task that already exists instead of creating a second one.
            if (e.error.httpCode == 409) {
                return findByKey(owner, dto.idempotencyKey)
                    ?: throw AppException(appError(ErrorKind.UNKNOWN, "That task already exists"))
            }
            throw e
        }
        return decodeList<AgentTaskDto>(body).firstOrNull()
            ?: throw AppException(appError(ErrorKind.UNKNOWN, "The task was created but could not be read back"))
    }

    private suspend fun findByKey(owner: String, key: String): AgentTaskDto? =
        decodeList<AgentTaskDto>(
            request(
                "GET",
                "agent_tasks?select=*&user_id=eq.${enc(owner)}&idempotency_key=eq.${enc(key)}&limit=1"
            )
        ).firstOrNull()

    suspend fun updateTask(taskId: String, patch: JsonObject) {
        request("PATCH", "agent_tasks?id=eq.${enc(taskId)}", patch.toString())
    }

    suspend fun listTasks(limit: Int = 20): List<AgentTaskDto> =
        decodeList(request("GET", "agent_tasks?select=*&order=created_at.desc&limit=$limit"))

    suspend fun getTask(taskId: String): AgentTaskDto? =
        decodeList<AgentTaskDto>(request("GET", "agent_tasks?select=*&id=eq.${enc(taskId)}&limit=1"))
            .firstOrNull()

    // ---- steps -------------------------------------------------------------

    suspend fun replaceSteps(taskId: String, steps: List<PlanStep>) {
        val owner = requireUser()
        val payload = buildJsonArray {
            steps.forEach { step ->
                add(
                    buildJsonObject {
                        put("task_id", taskId)
                        put("user_id", owner)
                        put("index", step.index)
                        put("title", step.title)
                        put("detail", step.detail)
                        step.toolHint?.let { put("tool_hint", it) }
                        put("status", step.status.wire)
                        step.output?.let { put("output", it.take(4000)) }
                        step.error?.let { put("error", it.take(1000)) }
                    }
                )
            }
        }
        if (steps.isEmpty()) return
        request(
            "POST",
            "agent_task_steps?on_conflict=task_id,index",
            payload.toString(),
            prefer = "resolution=merge-duplicates,return=minimal"
        )
    }

    suspend fun updateStep(taskId: String, step: PlanStep) {
        replaceSteps(taskId, listOf(step))
    }

    // ---- approvals ---------------------------------------------------------

    suspend fun createApproval(approval: ApprovalDto): String? {
        val owner = requireUser()
        val raw = Http.json.encodeToString(ApprovalDto.serializer(), approval)
        val obj = Http.json.parseToJsonElement(raw) as JsonObject
        val payload = buildJsonObject {
            obj.forEach { (key, value) -> if (key != "id" && key != "created_at") put(key, value) }
            put("user_id", owner)
        }
        val body = request("POST", "agent_approvals", payload.toString(), prefer = "return=representation")
        return decodeList<ApprovalDto>(body).firstOrNull()?.id
    }

    suspend fun decideApproval(approvalId: String, approved: Boolean) {
        val patch = buildJsonObject {
            put("status", if (approved) "approved" else "rejected")
            put("decided_at", isoNow())
        }
        request("PATCH", "agent_approvals?id=eq.${enc(approvalId)}", patch.toString())
    }

    // ---- execution log -----------------------------------------------------

    suspend fun log(
        taskId: String?,
        stepIndex: Int?,
        toolName: String?,
        integration: String,
        status: String,
        summary: String,
        durationMs: Int? = null
    ) {
        val owner = userId ?: return
        val payload = buildJsonObject {
            put("user_id", owner)
            taskId?.let { put("task_id", it) }
            stepIndex?.let { put("step_index", it) }
            toolName?.let { put("tool_name", it.take(120)) }
            put("integration", integration)
            put("status", status)
            put("summary", summary.take(600))
            durationMs?.let { put("duration_ms", it) }
        }
        runCatching { request("POST", "agent_execution_logs", payload.toString(), prefer = "return=minimal") }
            .onFailure { Log.w("execution log write failed", it) }
    }

    suspend fun recentLogs(taskId: String, limit: Int = 30): List<ExecutionLogDto> =
        decodeList(request("GET", "agent_execution_logs?select=*&task_id=eq.${enc(taskId)}&order=created_at.desc&limit=$limit"))

    // ---- integrations ------------------------------------------------------

    suspend fun integrations(): List<IntegrationDto> =
        decodeList(request("GET", "connected_integrations?select=*"))

    suspend fun saveIntegration(
        provider: String,
        status: String,
        accountLabel: String? = null,
        mcpUrl: String? = null,
        error: String? = null
    ) {
        val owner = requireUser()
        val payload = buildJsonObject {
            put("user_id", owner)
            put("provider", provider)
            put("status", status)
            accountLabel?.let { put("account_label", it.take(120)) }
            mcpUrl?.let { put("mcp_url", it.take(2048)) }
            put("last_error", error?.take(400))
            put("last_checked_at", isoNow())
        }
        request(
            "POST",
            "connected_integrations?on_conflict=user_id,provider",
            payload.toString(),
            prefer = "resolution=merge-duplicates,return=minimal"
        )
    }

    suspend fun disconnect(provider: String) {
        val owner = requireUser()
        val patch = buildJsonObject {
            put("status", "disconnected")
            put("mcp_url", null as String?)
            put("last_checked_at", isoNow())
        }
        request("PATCH", "connected_integrations?user_id=eq.${enc(owner)}&provider=eq.${enc(provider)}", patch.toString())
    }

    // ---- memory ------------------------------------------------------------

    suspend fun memory(projectId: String? = null, limit: Int = 40): List<MemoryDto> {
        val filter = if (projectId == null) "" else "&project_id=eq.${enc(projectId)}"
        return decodeList(request("GET", "agent_memory?select=*$filter&order=updated_at.desc&limit=$limit"))
    }

    suspend fun remember(kind: String, key: String, value: String, projectId: String? = null) {
        val owner = requireUser()
        val payload = buildJsonObject {
            put("user_id", owner)
            projectId?.let { put("project_id", it) }
            put("kind", kind)
            put("key", key.take(120))
            put("value", value.take(4000))
            put("source", "agent")
        }
        request("POST", "agent_memory", payload.toString(), prefer = "return=minimal")
    }

    suspend fun forget(memoryId: String) {
        request("DELETE", "agent_memory?id=eq.${enc(memoryId)}")
    }

    suspend fun clearProjectMemory(projectId: String) {
        request("DELETE", "agent_memory?project_id=eq.${enc(projectId)}")
    }

    // ---- plumbing ----------------------------------------------------------

    private fun requireUser(): String =
        userId ?: throw AppException(appError(ErrorKind.AUTH, "Sign in to use agent tasks"))

    private suspend fun request(
        method: String,
        path: String,
        body: String? = null,
        prefer: String = "return=minimal"
    ): String = withContext(Dispatchers.IO) {
        if (!config.isConfigured) throw AppException(appError(ErrorKind.CONFIG, "Backend not configured"))
        val token = auth.validAccessToken()
            ?: throw AppException(appError(ErrorKind.AUTH, "Sign in to use agent tasks"))
        val builder = Request.Builder()
            .url("${config.restBase}/$path")
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", "application/json")
            .addHeader("Prefer", prefer)
        when (method) {
            "POST" -> builder.post((body ?: "{}").toRequestBody(Http.JSON_MEDIA))
            "PATCH" -> builder.patch((body ?: "{}").toRequestBody(Http.JSON_MEDIA))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        try {
            Http.client.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw AppException(errorFrom(resp.code, text))
                text
            }
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            throw AppException(Http.networkError(t))
        }
    }

    private inline fun <reified T> decodeList(body: String): List<T> {
        if (body.isBlank()) return emptyList()
        return runCatching {
            Http.json.decodeFromString<List<T>>(body)
        }.getOrElse {
            Log.w("agent payload decode failed", it)
            emptyList()
        }
    }

    private fun errorFrom(code: Int, body: String): AppError {
        val base = Http.errorFromHttp(code, body)
        val message = when (code) {
            401, 403 -> "Your session cannot do that. Sign in again."
            404 -> "The agent tables are missing. Apply migration 0002_agent.sql."
            409 -> "That record already exists."
            else -> "Agent storage error (HTTP $code)"
        }
        return base.copy(message = message)
    }

    private fun isoNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}
