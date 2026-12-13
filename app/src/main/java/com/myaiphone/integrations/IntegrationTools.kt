package com.myaiphone.integrations

import com.myaiphone.agent.plan.ApprovalPolicy
import com.myaiphone.agent.plan.PermissionLevel
import com.myaiphone.agent.plan.PromptSafety
import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import com.myaiphone.phone.ToolRuntime
import com.myaiphone.ai.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Adapts MCP tools into the app's existing ToolDefinition contract, so the agent loop,
 * schema validation, approvals and logging apply to GitHub/Gmail exactly as they do to
 * phone actions.
 */
class McpToolFactory(
    private val client: McpClient,
    private val integration: Integration,
    private val mcpUrl: String
) {

    fun build(tools: List<McpToolDto>): List<ToolDefinition> = tools
        .filter { it.name.isNotBlank() }
        .map { dto -> definition(dto) }

    fun levelFor(tool: McpToolDto): PermissionLevel = ApprovalPolicy.levelFor(tool.name)

    private fun definition(dto: McpToolDto): ToolDefinition {
        val level = levelFor(dto)
        val schema = normalizeSchema(dto.inputSchema)
        return ToolDefinition(
            name = dto.name,
            description = buildString {
                append(integration.label).append(": ")
                append(dto.title.ifBlank { dto.name })
                if (dto.description.isNotBlank()) append(" — ").append(dto.description.take(600))
                append(" (permission level ").append(level.level).append(")")
            },
            parameters = schema,
            // Level 2 and 3 both route through the confirmation gate; the dialog copy
            // differs by level so the user always knows what they are approving.
            risk = if (level.requiresApproval) RiskLevel.SENSITIVE else RiskLevel.SAFE,
            summarize = { args ->
                val preview = args.keys().take(4).joinToString(", ")
                buildString {
                    append(integration.label).append(" · ").append(dto.title.ifBlank { dto.name })
                    if (preview.isNotBlank()) append(" (").append(preview).append(")")
                }
            },
            execute = { args ->
                // Nested arguments (arrays/objects) are passed through untouched.
                val call = client.call(integration, mcpUrl, dto.name, args.raw())
                val text = call.text.ifBlank { if (call.isError) "The integration reported an error" else "Done" }
                if (call.isError) {
                    ToolResult.fail(
                        PromptSafety.redact(text).take(1200),
                        "integration" to integration.provider,
                        "tool" to dto.name
                    )
                } else {
                    ToolResult.ok(
                        PromptSafety.redact(text).take(4000),
                        "integration" to integration.provider,
                        "tool" to dto.name
                    )
                }
            }
        )
    }

    /**
     * MCP servers may omit `type` or send a bare schema. Keep every schema that
     * declares properties (they are richer than ours) and fall back to an *open*
     * object otherwise, so unknown-but-valid arguments are not rejected locally.
     */
    private fun normalizeSchema(schema: JsonObject): JsonObject {
        val props = schema["properties"]
        if (props is JsonObject) return schema
        return kotlinx.serialization.json.buildJsonObject {
            put("type", JsonPrimitive("object"))
        }
    }

}

/**
 * Merges the phone allowlist with the currently loaded integration tools.
 * Phone tools always win a name collision, and unknown names are rejected.
 */
class CompositeToolRuntime(
    private val primary: ToolRuntime,
    var extra: List<ToolDefinition> = emptyList()
) : ToolRuntime {

    override fun specs(): List<ToolSpec> =
        primary.specs() + extra.map { ToolSpec(it.name, it.description, it.parameters) }

    override fun find(name: String): ToolDefinition? =
        primary.find(name) ?: extra.firstOrNull { it.name == name }

    override fun describe(name: String, args: JsonObject): String {
        val phone = primary.find(name)
        if (phone != null) return primary.describe(name, args)
        return extra.firstOrNull { it.name == name }?.summarize?.invoke(ToolArguments(args)) ?: name
    }

    override suspend fun execute(
        name: String,
        args: JsonObject,
        confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
    ): Execution {
        if (primary.find(name) != null) return primary.execute(name, args, confirm)
        val def = extra.firstOrNull { it.name == name }
            ?: return Execution.Rejected("tool \"$name\" is not in the allowlist")
        // Integration tools follow their published (open-world) MCP schema.
        McpSchema.validate(def.parameters, args)?.let { reason -> return Execution.Rejected(reason) }
        val validated = ToolArguments(args)
        if (def.risk == RiskLevel.SENSITIVE && !confirm(def, validated)) {
            return Execution.Denied("declined by the user")
        }
        return Execution.Completed(def.execute(validated))
    }
}
