package com.myaiphone.agent.plan

import com.myaiphone.agent.AgentConfig
import com.myaiphone.agent.AiGateway
import com.myaiphone.ai.ChatRequest
import com.myaiphone.ai.ChatResponse
import com.myaiphone.ai.Provider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPlannerTest {

    private class FakeGateway(private val reply: String, private val fail: Boolean = false) : AiGateway {
        var lastRequest: ChatRequest? = null
        override suspend fun stream(
            request: ChatRequest,
            onDelta: suspend (String) -> Unit
        ): ChatResponse {
            lastRequest = request
            if (fail) throw IllegalStateException("gateway down")
            reply.chunked(7).forEach { onDelta(it) }
            return ChatResponse(content = reply)
        }
    }

    private val config = AgentConfig(provider = Provider.OPENROUTER, model = "test/model", toolsEnabled = true)

    @Test
    fun `parses a plain JSON plan`() = runBlocking {
        val planner = AgentPlanner(
            FakeGateway("""{"steps":[{"title":"Read the issue","detail":"list comments"},{"title":"Fix it"}]}""")
        )
        val plan = planner.plan(config, "Fix the failing test")
        assertEquals(2, plan.steps.size)
        assertEquals(0, plan.steps[0].index)
        assertEquals(1, plan.steps[1].index)
        assertEquals("Read the issue", plan.steps[0].title)
        assertEquals("list comments", plan.steps[0].detail)
    }

    @Test
    fun `parses JSON wrapped in prose and fences`() = runBlocking {
        val reply = """
            Sure, here is the plan:
            ```json
            {"steps":[{"title":"Inspect repo","tool_hint":"GITHUB_GET_REPO"}]}
            ```
            Let me know!
        """.trimIndent()
        val plan = AgentPlanner(FakeGateway(reply)).plan(config, "Inspect")
        assertEquals(1, plan.steps.size)
        assertEquals("GITHUB_GET_REPO", plan.steps[0].toolHint)
    }

    @Test
    fun `caps the number of steps`() = runBlocking {
        val many = (1..12).joinToString(",") { """{"title":"Step $it"}""" }
        val plan = AgentPlanner(FakeGateway("""{"steps":[$many]}""")).plan(config, "Do many things", maxSteps = 4)
        assertEquals(4, plan.steps.size)
    }

    @Test
    fun `falls back when the model answers with prose`() = runBlocking {
        val plan = AgentPlanner(FakeGateway("I cannot help with that.")).plan(config, "Do something")
        assertEquals(1, plan.steps.size)
        assertTrue(plan.steps[0].title.isNotBlank())
        assertEquals("Do something", plan.objective)
    }

    @Test
    fun `falls back when the gateway fails`() = runBlocking {
        val plan = AgentPlanner(FakeGateway("", fail = true)).plan(config, "Do something")
        assertEquals(1, plan.steps.size)
        assertEquals(StepStatus.PENDING, plan.steps[0].status)
    }

    @Test
    fun `ignores steps without a title`() = runBlocking {
        val plan = AgentPlanner(FakeGateway("""{"steps":[{"detail":"no title"},{"title":"Real step"}]}"""))
            .plan(config, "Objective")
        assertEquals(1, plan.steps.size)
        assertEquals("Real step", plan.steps[0].title)
    }

    @Test
    fun `extractJsonObject survives nested braces and strings`() {
        val planner = AgentPlanner(FakeGateway(""))
        val json = planner.extractJsonObject("""prefix {"a":{"b":"}"},"c":[1,2]} suffix""")
        assertNotNull(json)
        assertEquals(setOf("a", "c"), json!!.keys)
    }

    @Test
    fun `plan render marks completed steps`() {
        val plan = AgentPlan(
            "obj",
            listOf(
                PlanStep(0, "one").withStatus(StepStatus.COMPLETED),
                PlanStep(1, "two")
            )
        )
        val rendered = plan.render()
        assertTrue(rendered.contains("[x] 1. one"))
        assertTrue(rendered.contains("[ ] 2. two"))
    }
}
