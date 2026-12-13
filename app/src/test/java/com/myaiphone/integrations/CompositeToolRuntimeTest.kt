package com.myaiphone.integrations

import com.myaiphone.agent.plan.ApprovalPolicy
import com.myaiphone.agent.plan.PermissionLevel
import com.myaiphone.ai.ChatRequest
import com.myaiphone.ai.ToolSpec
import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import com.myaiphone.phone.ToolRuntime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompositeToolRuntimeTest {

    private class FakePhone(private val defs: List<ToolDefinition>) : ToolRuntime {
        var executed = mutableListOf<String>()
        override fun specs() = defs.map { ToolSpec(it.name, it.description, it.parameters) }
        override fun find(name: String) = defs.firstOrNull { it.name == name }
        override fun describe(name: String, args: JsonObject) =
            find(name)?.summarize?.invoke(ToolArguments(args)) ?: name
        override suspend fun execute(
            name: String,
            args: JsonObject,
            confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
        ): Execution {
            val def = find(name) ?: return Execution.Rejected("unknown")
            executed.add(name)
            return Execution.Completed(def.execute(ToolArguments(args)))
        }
    }

    private fun phoneTool() = ToolDefinition(
        name = "flashlight_on",
        description = "Turn the torch on",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Turn the flashlight on" },
        execute = { ToolResult.ok("Flashlight is on") }
    )

    private fun mcpTool(
        name: String,
        level: PermissionLevel,
        schema: JsonObject,
        result: () -> ToolResult
    ) = ToolDefinition(
        name = name,
        description = "GitHub tool",
        parameters = schema,
        risk = if (level.requiresApproval) RiskLevel.SENSITIVE else RiskLevel.SAFE,
        summarize = { "GitHub · $name" },
        execute = { result() }
    )

    private val issueSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("title", buildJsonObject { put("type", "string") })
            }
        )
        put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("title")) })
    }

    @Test
    fun `phone tools keep their own path`() = runBlocking {
        val phone = FakePhone(listOf(phoneTool()))
        val composite = CompositeToolRuntime(phone, emptyList())
        val result = composite.execute("flashlight_on", JsonObject(emptyMap())) { _, _ -> true }
        assertTrue(result is Execution.Completed)
        assertEquals(listOf("flashlight_on"), phone.executed)
    }

    @Test
    fun `level 1 integration tool runs without asking`() = runBlocking {
        val read = mcpTool("GITHUB_GET_REPO", PermissionLevel.READ_ONLY, issueSchema) { ToolResult.ok("repo data") }
        val composite = CompositeToolRuntime(FakePhone(emptyList()), listOf(read))
        var asked = false
        val result = composite.execute("GITHUB_GET_REPO", buildJsonObject { put("title", "x") }) { _, _ ->
            asked = true
            true
        }
        assertTrue(result is Execution.Completed)
        assertEquals(false, asked)
    }

    @Test
    fun `level 2 tool is denied when the user rejects`() = runBlocking {
        val modify = mcpTool("GITHUB_CREATE_AN_ISSUE", PermissionLevel.MODIFY, issueSchema) {
            ToolResult.ok("created")
        }
        val composite = CompositeToolRuntime(FakePhone(emptyList()), listOf(modify))
        val result = composite.execute("GITHUB_CREATE_AN_ISSUE", buildJsonObject { put("title", "bug") }) { _, _ -> false }
        assertTrue(result is Execution.Denied)
    }

    @Test
    fun `level 3 tool never runs without explicit approval`() = runBlocking {
        var executed = false
        val send = mcpTool("GMAIL_SEND_EMAIL", PermissionLevel.SENSITIVE, issueSchema) {
            executed = true
            ToolResult.ok("sent")
        }
        val composite = CompositeToolRuntime(FakePhone(emptyList()), listOf(send))
        val denied = composite.execute("GMAIL_SEND_EMAIL", buildJsonObject { put("title", "hi") }) { _, _ -> false }
        assertTrue(denied is Execution.Denied)
        assertEquals(false, executed)

        val approved = composite.execute("GMAIL_SEND_EMAIL", buildJsonObject { put("title", "hi") }) { _, _ -> true }
        assertTrue(approved is Execution.Completed)
        assertTrue(executed)
    }

    @Test
    fun `unknown tool names are rejected by the allowlist`() = runBlocking {
        val composite = CompositeToolRuntime(FakePhone(listOf(phoneTool())), emptyList())
        val result = composite.execute("GITHUB_SCARY_TOOL", JsonObject(emptyMap())) { _, _ -> true }
        assertTrue(result is Execution.Rejected)
    }

    @Test
    fun `integration arguments are validated before execution`() = runBlocking {
        val modify = mcpTool("GITHUB_CREATE_AN_ISSUE", PermissionLevel.MODIFY, issueSchema) {
            ToolResult.ok("created")
        }
        val composite = CompositeToolRuntime(FakePhone(emptyList()), listOf(modify))
        val result = composite.execute("GITHUB_CREATE_AN_ISSUE", JsonObject(emptyMap())) { _, _ -> true }
        assertTrue(result is Execution.Rejected)
        assertTrue((result as Execution.Rejected).reason.contains("title"))
    }

    @Test
    fun `specs merge phone and integration tools`() {
        val phone = FakePhone(listOf(phoneTool()))
        val read = mcpTool("GITHUB_GET_REPO", PermissionLevel.READ_ONLY, issueSchema) { ToolResult.ok("ok") }
        val composite = CompositeToolRuntime(phone, listOf(read))
        val names = composite.specs().map { it.name }
        assertTrue(names.contains("flashlight_on"))
        assertTrue(names.contains("GITHUB_GET_REPO"))
    }

    @Test
    fun `composio tool names map to the documented permission levels`() {
        assertEquals(PermissionLevel.READ_ONLY, ApprovalPolicy.levelFor("GITHUB_LIST_PULL_REQUESTS"))
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("GITHUB_CREATE_A_PULL_REQUEST"))
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("GMAIL_SEND_EMAIL"))
    }
}
