package com.myaiphone.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar

class DialogueEngineTest {

    private val engine = DialogueEngine()
    private val noon: Date = GregorianCalendar(2026, Calendar.DECEMBER, 13, 12, 34).time

    @Test
    fun `greetings are answered locally`() {
        val reply = engine.reply("Hello!", DialogueEngine.Context(now = noon))
        assertTrue(reply.handled)
        assertTrue(reply.text.contains("Hello"))
    }

    @Test
    fun `commands are not swallowed by templates`() {
        val reply = engine.reply("open settings and turn on wifi", DialogueEngine.Context(now = noon))
        assertFalse(reply.handled)
    }

    @Test
    fun `time comes from the injected clock`() {
        val reply = engine.reply("what time is it?", DialogueEngine.Context(now = noon))
        assertTrue(reply.handled)
        assertTrue(reply.text.contains("12:34"))
    }

    @Test
    fun `capabilities mention the real model state`() {
        val withoutModel = engine.reply("what can you do", DialogueEngine.Context(now = noon, modelReady = false))
        assertTrue(withoutModel.text.contains("Needle 3 is not installed"))
        val withModel = engine.reply("what can you do", DialogueEngine.Context(now = noon, modelReady = true))
        assertFalse(withModel.text.contains("not installed"))
    }

    @Test
    fun `thanks and goodbye are handled`() {
        assertTrue(engine.reply("thanks!", DialogueEngine.Context(now = noon)).handled)
        assertTrue(engine.reply("bye", DialogueEngine.Context(now = noon)).handled)
    }

    @Test
    fun `amharic greeting is recognised`() {
        val reply = engine.reply("ሰላም", DialogueEngine.Context(now = noon))
        assertTrue(reply.handled)
    }

    @Test
    fun `identity answer is honest about the two layers`() {
        val reply = engine.reply("who are you", DialogueEngine.Context(now = noon))
        assertTrue(reply.handled)
        assertTrue(reply.text.contains("Needle 3"))
        assertTrue(reply.text.contains("templates"))
    }
}
