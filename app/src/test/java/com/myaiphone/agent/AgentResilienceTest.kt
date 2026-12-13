package com.myaiphone.agent

import com.myaiphone.ai.ChatRequest
import com.myaiphone.ai.ChatResponse
import com.myaiphone.ai.Provider
import com.myaiphone.ai.ToolSpec
import com.myaiphone.ai.WireFunction
import com.myaiphone.ai.WireToolCall
import com.myaiphone.core.AppException
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.appError
import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import com.myaiphone.phone.ToolRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2 behaviour: retries, duplicate suppression, step budget. */
class AgentResilienceTest {

    private val config = AgentConfig(Provider.OPENROUTER, "test/model", toolsEnabled = true, maxSteps = 3)

    private class CountingRuntime : ToolRuntime {
        var executions = 0
        private val def = ToolDefinition(
            name = "press_back",
            description = "back",
            parameters = Schemas.obj(),
            risk = RiskLevel.SAFE,
            summarize = { "go back" },
            execute = { ToolResult.ok("went back") }
        )

        override fun specs(): List<ToolSpec> = listOf(ToolSpec(def.name, def.description, def.parameters))
        override fun find(name: String): ToolDefinition? = def.takeIf { it.name == name }
        override fun describe(name: String, args: JsonObject): String = "go back"
        override suspend fun execute(
            name: String,
            args: JsonObject,
            confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
        ): Execution {
            if (find(name) == null) return Execution.Rejected("unknown")
            executions++
            return Execution.Completed(ToolResult.ok("went back"))
        }
    }

    private fun call(id: String = "c1") = WireToolCall(
        id = id,
        function = WireFunction("press_back", "{}")
    )

    @Test
    fun `transient network failure is retried before any text is shown`() = runBlocking {
        val runtime = CountingRuntime()
        var calls = 0
        val gateway = object : AiGateway {
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
                calls++
                if (calls == 1) throw AppException(appError(ErrorKind.NETWORK, "connection reset"))
                onDelta("Done")
                return ChatResponse(content = "Done")
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, runtime).run(config, emptyList(), "go back", null, { _, _ -> true }) { events.add(it) }

        assertEquals(2, calls)
        assertTrue(events.any { it is AgentEvent.Retry })
        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("Done", completed.text)
    }

    @Test
    fun `no retry once text has been streamed to the user`() = runBlocking {
        var calls = 0
        val gateway = object : AiGateway {
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
                calls++
                delay(1)
                onDelta("partial")
                throw AppException(appError(ErrorKind.NETWORK, "dropped mid-stream"))
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, CountingRuntime()).run(config, emptyList(), "hi", null, { _, _ -> true }) { events.add(it) }

        assertEquals(1, calls)
        assertEquals(ErrorKind.NETWORK, events.filterIsInstance<AgentEvent.Failed>().single().error.kind)
        assertTrue(events.none { it is AgentEvent.Retry })
    }

    @Test
    fun `identical tool call is suppressed instead of executed twice`() = runBlocking {
        val runtime = CountingRuntime()
        val responses = mutableListOf(
            ChatResponse(toolCalls = listOf(call("c1"))),
            ChatResponse(toolCalls = listOf(call("c2"))),
            ChatResponse(content = "It is already done.")
        )
        val gateway = object : AiGateway {
            val requests = mutableListOf<ChatRequest>()
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
                requests.add(request)
                return responses.removeAt(0)
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(gateway, runtime).run(config, emptyList(), "go back twice", null, { _, _ -> true }) { events.add(it) }

        assertEquals(1, runtime.executions)
        val duplicate = gateway.requests.last().messages.first { it.role == "tool" && it.content.contains("DUPLICATE") }
        assertTrue(duplicate.content.contains("Do not repeat"))
        assertTrue(events.any { it is AgentEvent.Completed })
    }

    @Test
    fun `final step injects a landing prompt instead of another tool round`() = runBlocking {
        val runtime = CountingRuntime()
        val gateway = object : AiGateway {
            val requests = mutableListOf<ChatRequest>()
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit): ChatResponse {
                requests.add(request)
                return if (requests.size < 3) ChatResponse(toolCalls = listOf(call("c${requests.size}")))
                else ChatResponse(content = "Stopped here.")
            }
        }
        AgentEngine(gateway, runtime).run(
            config.copy(maxSteps = 2),
            emptyList(),
            "keep going",
            null,
            { _, _ -> true }
        ) { }

        val second = gateway.requests[1]
        assertTrue(second.messages.any { it.role == "system" && it.content.contains("STEP BUDGET EXHAUSTED") })
        // The loop stops after the budget rather than calling the model forever.
        assertEquals(2, gateway.requests.size)
    }

    @Test
    fun `step events report progress`() = runBlocking {
        val events = mutableListOf<AgentEvent>()
        val gateway = object : AiGateway {
            override suspend fun stream(request: ChatRequest, onDelta: suspend (String) -> Unit) =
                ChatResponse(content = "hello")
        }
        AgentEngine(gateway, CountingRuntime()).run(config, emptyList(), "hi", null, { _, _ -> true }) { events.add(it) }
        val step = events.filterIsInstance<AgentEvent.Step>().single()
        assertEquals(1, step.index)
        assertEquals(3, step.total)
    }
}
