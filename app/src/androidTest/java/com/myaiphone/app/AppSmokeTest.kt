package com.myaiphone.app

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.myaiphone.app.ai.AiProvider
import com.myaiphone.app.agent.ToolCatalog
import com.myaiphone.app.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Local-only smoke checks. No provider key, network, overlay, microphone, or camera is needed. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @Test
    fun mainActivityLaunchesWithPrimaryNavigation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            assertNotNull(activity)
            var titleVisible = false
            var chatVisible = false
            var settingsVisible = false
            instrumentation.runOnMainSync {
                val root = activity.window.decorView
                titleVisible = containsText(root, "MY AI PHONE")
                chatVisible = containsText(root, "Chat")
                settingsVisible = containsText(root, "Settings")
            }
            assertTrue("The app title should be visible", titleVisible)
            assertTrue("Chat navigation should be visible", chatVisible)
            assertTrue("Settings navigation should be visible", settingsVisible)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun localConversationCanBeCreatedReadAndDeleted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as MyAiPhoneApp
        val id = app.database.createConversation("CI local storage smoke test")
        try {
            app.database.addMessage(id, "user", "Stored locally")
            val messages = app.database.messages(id)
            assertEquals(1, messages.size)
            assertEquals("user", messages.single().role)
            assertEquals("Stored locally", messages.single().content)
        } finally {
            app.database.deleteConversation(id)
        }
        assertTrue(app.database.conversations().none { it.id == id })
    }

    @Test
    fun providerSecretIsEncryptedAtRestAndCanBeDeleted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as MyAiPhoneApp
        val testOnlyKey = "ci-secret-not-a-real-provider-key"
        try {
            app.secrets.save(AiProvider.GROQ, testOnlyKey)
            assertTrue(app.secrets.hasKey(AiProvider.GROQ))
            assertEquals(testOnlyKey, app.secrets.read(AiProvider.GROQ))
            val stored = context.getSharedPreferences("encrypted_provider_secrets", 0)
                .getString(AiProvider.GROQ.id, "").orEmpty()
            assertFalse("The preference value must not contain the plaintext test key", stored.contains(testOnlyKey))
        } finally {
            app.secrets.delete(AiProvider.GROQ)
        }
        assertFalse(app.secrets.hasKey(AiProvider.GROQ))
    }

    @Test
    fun phoneToolValidationRejectsUnknownAndOutOfRangeRequests() {
        assertNull(ToolCatalog.validate("run_shell", "{}"))
        assertNull(ToolCatalog.validate("set_media_volume", "{\"percent\":101}"))
        assertNotNull(ToolCatalog.validate("set_media_volume", "{\"percent\":50}"))
    }

    private fun containsText(view: View, expected: String): Boolean {
        if (view is TextView && view.text?.toString()?.contains(expected, ignoreCase = true) == true) return true
        if (view !is ViewGroup) return false
        for (index in 0 until view.childCount) if (containsText(view.getChildAt(index), expected)) return true
        return false
    }
}
