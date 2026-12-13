package com.myaiphone.phone

import android.content.Context
import com.myaiphone.ai.ToolSpec
import com.myaiphone.core.Log
import com.myaiphone.data.local.ActionLogDao
import com.myaiphone.data.local.ActionLogEntity
import com.myaiphone.phone.actions.ActionDeps
import com.myaiphone.phone.actions.AppTools
import com.myaiphone.phone.actions.CommsTools
import com.myaiphone.phone.actions.ConnectivityTools
import com.myaiphone.phone.actions.DisplayTools
import com.myaiphone.phone.actions.ScreenTools
import com.myaiphone.phone.actions.SoundTools
import com.myaiphone.phone.actions.TimeTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

interface ToolRuntime {
    fun specs(): List<ToolSpec>
    fun find(name: String): ToolDefinition?
    fun describe(name: String, args: JsonObject): String
    suspend fun execute(
        name: String,
        args: JsonObject,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
    ): Execution
}

sealed class Validation {
    data class Valid(val args: ToolArguments) : Validation()
    data class Invalid(val reason: String) : Validation()
}

sealed class Execution {
    data class Completed(val result: ToolResult) : Execution()
    data class Denied(val reason: String) : Execution()
    data class Rejected(val reason: String) : Execution()
}

/**
 * The complete, static allowlist of phone tools. Nothing outside this registry can be
 * executed, arguments are validated against the published JSON schema first, and
 * sensitive actions require an explicit user confirmation.
 */
class PhoneActionManager(
    context: Context,
    private val actionLogDao: ActionLogDao? = null
) : ToolRuntime {
    private val deps = ActionDeps(context.applicationContext)

    val tools: List<ToolDefinition> = buildList {
        addAll(ScreenTools.all())
        addAll(AppTools.all(deps))
        addAll(SoundTools.all(deps))
        addAll(ConnectivityTools.all(deps))
        addAll(DisplayTools.all(deps))
        addAll(TimeTools.all(deps))
        addAll(CommsTools.all(deps))
    }.distinctBy { it.name }

    private val byName: Map<String, ToolDefinition> = tools.associateBy { it.name }

    override fun specs(): List<ToolSpec> = tools.map { ToolSpec(it.name, it.description, it.parameters) }

    override fun find(name: String): ToolDefinition? = byName[name]

    fun isSensitive(name: String): Boolean = byName[name]?.risk == RiskLevel.SENSITIVE

    override fun describe(name: String, args: JsonObject): String =
        byName[name]?.summarize?.invoke(ToolArguments(args)) ?: name

    // ---- validation ----

    fun validate(name: String, args: JsonObject): Validation {
        val def = byName[name] ?: return Validation.Invalid("Unknown tool \"$name\"")
        return ToolValidator.validate(def, args)
    }

    // ---- execution ----

    override suspend fun execute(
        name: String,
        args: JsonObject,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
    ): Execution = executeTool(name, args, null, confirm)

    suspend fun executeTool(
        name: String,
        args: JsonObject,
        conversationId: String?,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
    ): Execution {
        val def = byName[name] ?: return Execution.Rejected("Tool \"$name\" is not in the allowlist")
        val validated = ToolValidator.validate(def, args)
        if (validated is Validation.Invalid) {
            return Execution.Rejected(validated.reason)
        }
        val toolArgs = (validated as Validation.Valid).args

        if (def.risk == RiskLevel.SENSITIVE) {
            val approved = confirm(def, toolArgs)
            if (!approved) {
                record(name, args, "User declined", false, conversationId, def.risk)
                return Execution.Denied("User declined the action")
            }
        }

        val result = try {
            def.execute(toolArgs)
        } catch (t: Throwable) {
            Log.w("Tool $name failed", t)
            ToolResult.fail("The action failed on this device: ${t.javaClass.simpleName}")
        }
        record(name, args, result.message, result.success, conversationId, def.risk)
        return Execution.Completed(result)
    }

    private suspend fun record(
        name: String,
        args: JsonObject,
        summary: String,
        success: Boolean,
        conversationId: String?,
        risk: RiskLevel
    ) {
        val dao = actionLogDao ?: return
        runCatching {
            dao.insert(
                ActionLogEntity(
                    id = UUID.randomUUID().toString(),
                    conversationId = conversationId,
                    toolName = name,
                    argumentsJson = args.toString().take(2000),
                    resultSummary = summary.take(500),
                    success = success,
                    createdAt = System.currentTimeMillis(),
                    riskLevel = risk.wire
                )
            )
        }.onFailure { Log.w("Could not persist action log", it) }
    }

}
