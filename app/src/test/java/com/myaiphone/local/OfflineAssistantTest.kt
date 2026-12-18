package com.myaiphone.local

import com.myaiphone.ai.ToolSpec
import com.myaiphone.data.local.LocalMemoryDao
import com.myaiphone.data.local.LocalMemoryEntity
import com.myaiphone.phone.Execution
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import com.myaiphone.phone.ToolRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAssistantTest {

    private class FakeBrain(
        override val ready: Boolean,
        private val outcome: NeedleOutcome
    ) : LocalBrain {
        override val state: StateFlow<ModelSnapshot> = MutableStateFlow(
            ModelSnapshot(state = if (ready) ModelState.READY else ModelState.NOT_INSTALLED)
        )

        override suspend fun interpret(turns: List<Pair<String, String>>, tools: List<ToolSpec>) = outcome
        override suspend fun embed(text: String): FloatArray? =
            if (ready) FloatArray(4) { text.length.toFloat() } else null
    }

    private class FakeTools(private val definitions: List<ToolDefinition>) : ToolRuntime {
        val executed = mutableListOf<String>()
        override fun specs() = definitions.map { ToolSpec(it.name, it.description, it.parameters) }
        override fun find(name: String) = definitions.firstOrNull { it.name == name }
        override fun describe(name: String, args: JsonObject) = name
        override suspend fun execute(
            name: String,
            args: JsonObject,
            confirm: suspend (ToolDefinition, ToolArguments) -> Boolean
        ): Execution {
            val def = find(name) ?: return Execution.Rejected("not in the allowlist")
            if (def.risk == RiskLevel.SENSITIVE && !confirm(def, ToolArguments(args))) {
                return Execution.Denied("declined")
            }
            executed.add(name)
            return Execution.Completed(def.execute(ToolArguments(args)))
        }
    }

    private class FakeMemoryDao : LocalMemoryDao {
        private val rows = mutableListOf<LocalMemoryEntity>()
        private var next = 1L
        override suspend fun insert(entry: LocalMemoryEntity): Long {
            val id = next++
            rows.add(entry.copy(id = id))
            return id
        }
        override suspend fun recent(limit: Int) = rows.takeLast(limit)
        override suspend fun byId(id: Long) = rows.firstOrNull { it.id == id }
        override suspend fun delete(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun clear() = rows.clear()
        override suspend fun count() = rows.size
    }

    private fun tool(name: String, risk: RiskLevel, onRun: () -> ToolResult) = ToolDefinition(
        name = name,
        description = "test tool",
        parameters = Schemas.obj(),
        risk = risk,
        summarize = { "Run $name" },
        execute = { onRun() }
    )

    private fun assistant(
        brain: LocalBrain,
        tools: ToolRuntime,
        dao: LocalMemoryDao = FakeMemoryDao()
    ) = OfflineAssistant(brain, tools, MemoryRepository(dao))

    @Test
    fun `small talk never needs the model`() = runBlocking {
        val assistant = assistant(FakeBrain(false, NeedleOutcome.Unavailable(ModelState.NOT_INSTALLED, "")), FakeTools(emptyList()))
        val reply = assistant.respond("hello", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.DIALOGUE, reply.kind)
        assertTrue(reply.text.contains("Hello"))
    }

    @Test
    fun `tool calls are executed and reported from the real result`() = runBlocking {
        val tools = FakeTools(listOf(tool("open_app", RiskLevel.SAFE) { ToolResult.ok("Settings is open") }))
        val brain = FakeBrain(true, NeedleOutcome.ToolCall("open_app", mapOf("name" to "Settings"), "raw"))
        val reply = assistant(brain, tools).respond("open settings", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.TOOL, reply.kind)
        assertEquals("open_app", reply.toolName)
        assertTrue(reply.verified)
        assertEquals("Settings is open", reply.text)
        assertEquals(listOf("open_app"), tools.executed)
    }

    @Test
    fun `sensitive tools ask first and do nothing when rejected`() = runBlocking {
        val tools = FakeTools(listOf(tool("send_sms", RiskLevel.SENSITIVE) { ToolResult.ok("sent") }))
        val brain = FakeBrain(true, NeedleOutcome.ToolCall("send_sms", mapOf("to" to "123"), "raw"))
        var asked = false
        val reply = assistant(brain, tools).respond("text 123 hi", { _, _ -> asked = true; false })
        assertTrue(asked)
        assertEquals(OfflineAssistant.Kind.TOOL, reply.kind)
        assertFalse(reply.verified)
        assertTrue(tools.executed.isEmpty())
    }

    @Test
    fun `unknown tools are refused instead of guessed`() = runBlocking {
        val brain = FakeBrain(true, NeedleOutcome.ToolCall("run_shell", emptyMap(), "raw"))
        val reply = assistant(brain, FakeTools(emptyList())).respond("umount the system", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.ERROR, reply.kind)
        assertTrue(reply.text.contains("not in the tool registry"))
    }

    @Test
    fun `without a model the assistant says so and does not guess`() = runBlocking {
        val brain = FakeBrain(false, NeedleOutcome.Unavailable(ModelState.NOT_INSTALLED, ""))
        val reply = assistant(brain, FakeTools(emptyList())).respond("turn on bluetooth", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.NEEDS_MODEL, reply.kind)
        assertTrue(reply.text.contains("needle3.cact"))
    }

    @Test
    fun `remember and recall use local memory`() = runBlocking {
        val assistant = assistant(FakeBrain(true, NeedleOutcome.Answer("ok", "raw")), FakeTools(emptyList()))
        val saved = assistant.respond("remember the garage code is 4411", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.MEMORY, saved.kind)
        assertTrue(saved.text.contains("embedding"))

        val recalled = assistant.respond("what do you remember about garage", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.MEMORY, recalled.kind)
        assertTrue(recalled.text.contains("4411"))
    }

    @Test
    fun `unparsable model output is reported with the raw payload`() = runBlocking {
        val brain = FakeBrain(true, NeedleOutcome.Unparsable("{\"weird\":1}", "No text or tool call in the response."))
        val reply = assistant(brain, FakeTools(emptyList())).respond("do something", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.ERROR, reply.kind)
        assertTrue(reply.text.contains("weird"))
    }

    @Test
    fun `argument strings are coerced to the schema types`() {
        val schema = Schemas.obj(
            required = listOf("level", "on"),
            props = mapOf("level" to Schemas.integer("brightness"), "on" to Schemas.boolean("enable"))
        )
        val assistant = assistant(FakeBrain(false, NeedleOutcome.Answer("", "raw")), FakeTools(emptyList()))
        // Guard the fixture first: if the schema itself were wrong the coerce check below
        // would be meaningless.
        val declared = ((schema["properties"] as kotlinx.serialization.json.JsonObject)["level"]
            as kotlinx.serialization.json.JsonObject)["type"]
            .let { (it as kotlinx.serialization.json.JsonPrimitive).content }
        assertEquals("schema must declare an integer, got: $schema", "integer", declared)

        val coerced = assistant.coerce(schema, mapOf("level" to "40", "on" to "true"))
        val level = coerced["level"] as kotlinx.serialization.json.JsonPrimitive
        val flag = coerced["on"] as kotlinx.serialization.json.JsonPrimitive
        assertEquals("40", level.content)
        assertEquals("true", flag.content)
        // Coercion (not concatenation): the values must stop being JSON strings.
        assertFalse(level.isString)
        assertFalse(flag.isString)
    }

    @Test
    fun `blank input is answered with the model status line`() = runBlocking {
        val reply = assistant(FakeBrain(false, NeedleOutcome.Answer("", "raw")), FakeTools(emptyList()))
            .respond("   ", { _, _ -> true })
        assertEquals(OfflineAssistant.Kind.DIALOGUE, reply.kind)
        assertTrue(reply.text.contains("No model is loaded"))
    }

    @Test
    fun `memory dao wiring persists rows`() = runBlocking {
        val dao = FakeMemoryDao()
        val repo = MemoryRepository(dao)
        repo.remember("one", "note", floatArrayOf(1f, 0f))
        repo.remember("two", "note", null)
        assertEquals(2, repo.count())
    }
}
