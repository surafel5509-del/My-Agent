package com.myaiphone.agent

import com.myaiphone.ai.ChatRequest
import com.myaiphone.ai.ChatResponse
import com.myaiphone.ai.Provider
import com.myaiphone.ai.ToolSpec
import com.myaiphone.ai.WireFunction
import com.myaiphone.ai.WireToolCall
import com.myaiphone.core.AppException
import com.myaiphone.core.appError
import com.myaiphone.core.ErrorKind
import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import com.myaiphone.phone.ToolRuntime
import com.myaiphone.phone.Validation
import com.myaiphone.phone.ToolValidator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEngineTest {

    /** Fake phone layer: records calls and returns scripted results. */
    private class FakeRuntime(
        private val definitions: List<ToolDefinition>
    ) : ToolRuntime {
        val executed = mutableListOf<String>()
        override fun specs(): List<ToolSpec> = definitions.map { ToolSpec(it.name, it.description, it.parameters) }
        override fun find(name: String): ToolDefinition? = definitions.firstOrNull { it.name == name }
        override fun describe(name: String, args: JsonObject): String =
            find(name)?.summarize?.invoke(ToolArguments(args)) ?: name
        override suspend fun execute(
            name: String,
            args: JsonObject,
            confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
        ): Execution {
            val def = find(name) ?: return Execution.Rejected("not allowed")
            when (val v = ToolValidator.validate(def, args)) {
                is Validation.Invalid -> return Execution.Rejected(v.reason)
                is Validation.Valid -> {
                    if (def.risk == RiskLevel.SENSITIVE && !confirm(def, v.args)) {
                        return Execution.Denied("declined")
                    }
                    executed.add(name)
                    return Execution.Completed(def.execute(v.args))
                }
            }
        }
    }

    private fun tool(name: String, risk: RiskLevel, result: ToolResult = ToolResult.ok("$name done")) =
        ToolDefinition(
            name = name,
            description = name,
            parameters = Schemas.obj(
                required = listOf("value"),
                props = mapOf("value" to Schemas.string("v"))
            ),
            risk = risk,
            summarize = { "$name with value" },
            execute = { result }
        )

    private class ScriptedGateway(private val responses: MutableList<ChatResponse>) : AiGateway {
        val requests = mutableListOf<ChatRequest>()
        override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
            requests.add(request)
            val response = responses.removeAt(0)
            val text = response.content
            if (text != null && text.isNotEmpty()) onDelta(text)
            return response
        }
    }

    private fun call(id: String, name: String, args: String) =
        WireToolCall(id = id, function = WireFunction(name = name, arguments = args))

    private val config = AgentConfig(
        provider = Provider.OPENROUTER,
        model = "test/model",
        toolsEnabled = true
    )

    @Test
    fun `safe tool is executed then final answer is produced`() = runBlocking {
        val runtime = FakeRuntime(listOf(tool("click_element", RiskLevel.SAFE)))
        val gateway = ScriptedGateway(
            mutableListOf(
                ChatResponse(content = "", toolCalls = listOf(call("c1", "click_element", "{\"value\":\"Send\"}"))),
                ChatResponse(content = "Tapped Send for you.")
            )
        )
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, runtime).run(
            config = config,
            history = emptyList(),
            userText = "tap send",
            screenContext = null,
            confirm = { _, _ -> true },
            onEvent = { events.add(it) }
        )

        assertEquals(listOf("click_element"), runtime.executed)
        assertTrue(events.any { it is AgentEvent.ToolFinished && it.success })
        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("Tapped Send for you.", completed.text)
        assertEquals(1, completed.actions.size)
        // The tool result must be fed back to the model before it answers.
        assertEquals(2, gateway.requests.size)
        assertTrue(gateway.requests[1].messages.any { it.role == "tool" && it.content.contains("SUCCESS") })
    }

    @Test
    fun `sensitive tool asks for confirmation and is skipped when denied`() = runBlocking {
        val runtime = FakeRuntime(listOf(tool("set_brightness", RiskLevel.SENSITIVE)))
        val gateway = ScriptedGateway(
            mutableListOf(
                ChatResponse(toolCalls = listOf(call("c1", "set_brightness", "{\"value\":\"80\"}"))),
                ChatResponse(content = "I did not change the brightness.")
            )
        )
        val events = mutableListOf<AgentEvent>()
        var confirmations = 0
        AgentEngine(gateway, runtime).run(
            config = config,
            history = emptyList(),
            userText = "make it brighter",
            screenContext = null,
            confirm = { _, _ -> confirmations++; false },
            onEvent = { events.add(it) }
        )

        assertEquals(1, confirmations)
        assertTrue(runtime.executed.isEmpty())
        assertTrue(events.any { it is AgentEvent.AwaitingConfirmation })
        val toolResult = gateway.requests[1].messages.first { it.role == "tool" }
        assertTrue(toolResult.content.contains("USER DECLINED"))
        assertTrue(events.filterIsInstance<AgentEvent.Completed>().single().actions.single().success.not())
    }

    @Test
    fun `unknown tool name is rejected without executing anything`() = runBlocking {
        val runtime = FakeRuntime(listOf(tool("press_back", RiskLevel.SAFE)))
        val gateway = ScriptedGateway(
            mutableListOf(
                ChatResponse(toolCalls = listOf(call("c1", "run_shell", "{\"value\":\"rm -rf /\"}"))),
                ChatResponse(content = "I can't run shell commands.")
            )
        )
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, runtime).run(
            config = config,
            history = emptyList(),
            userText = "delete everything",
            screenContext = null,
            confirm = { _, _ -> true },
            onEvent = { events.add(it) }
        )

        assertTrue(runtime.executed.isEmpty())
        val toolMessage = gateway.requests[1].messages.first { it.role == "tool" }
        assertTrue(toolMessage.content.contains("not available"))
        assertTrue(events.any { it is AgentEvent.Completed })
    }

    @Test
    fun `invalid tool arguments are rejected before execution`() = runBlocking {
        val runtime = FakeRuntime(listOf(tool("click_element", RiskLevel.SAFE)))
        val gateway = ScriptedGateway(
            mutableListOf(
                ChatResponse(toolCalls = listOf(call("c1", "click_element", "{\"wrong\":1}"))),
                ChatResponse(content = "I need a button label.")
            )
        )
        AgentEngine(gateway, runtime).run(
            config = config,
            history = emptyList(),
            userText = "tap it",
            screenContext = null,
            confirm = { _, _ -> true },
            onEvent = { }
        )
        assertTrue(runtime.executed.isEmpty())
    }

    @Test
    fun `gateway errors surface as a failed event`() = runBlocking {
        val runtime = FakeRuntime(emptyList())
        val gateway = object : AiGateway {
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
                throw AppException(appError(ErrorKind.RATE_LIMIT, "slow down"))
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, runtime).run(
            config = config,
            history = emptyList(),
            userText = "hi",
            screenContext = null,
            confirm = { _, _ -> true },
            onEvent = { events.add(it) }
        )
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertEquals(ErrorKind.RATE_LIMIT, failed.error.kind)
    }

    @Test
    fun `tools are omitted when the user disabled phone actions`() = runBlocking {
        val runtime = FakeRuntime(listOf(tool("press_back", RiskLevel.SAFE)))
        val gateway = ScriptedGateway(mutableListOf(ChatResponse(content = "Just advice.")))
        AgentEngine(gateway, runtime).run(
            config = config.copy(toolsEnabled = false),
            history = emptyList(),
            userText = "what now?",
            screenContext = null,
            confirm = { _, _ -> true },
            onEvent = { }
        )
        assertTrue(gateway.requests.single().tools.isNullOrEmpty())
        assertFalse(gateway.requests.single().messages.any { it.role == "tool" })
    }
}
