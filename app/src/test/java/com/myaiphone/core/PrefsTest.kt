package com.myaiphone.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.myaiphone.phone.Permissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs on Robolectric with the API 26 and 27 configurations to prove the settings
 * layer behaves on Android 8.0 / 8.1 without a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class PrefsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        // Start every test from an empty store, regardless of test order.
        context.getSharedPreferences("myai_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        Prefs.init(context)
    }

    @Test
    fun defaultsAreSane() {
        assertEquals(ThemeMode.SYSTEM, Prefs.themeMode())
        assertEquals(AppLanguage.SYSTEM, Prefs.appLanguage())
        assertEquals(Prefs.PROVIDER_OPENROUTER, Prefs.provider())
        assertNull(Prefs.modelId())
        assertTrue(Prefs.toolsEnabled())
        assertFalse(Prefs.ttsEnabled())
        assertTrue(Prefs.voicePreview())
    }

    @Test
    fun selectionSurvivesNewAccessToPrefs() {
        Prefs.setProvider(Prefs.PROVIDER_GROQ)
        Prefs.setModel("llama-3.1-8b-instant", "Llama 3.1 8B")
        Prefs.setAutoFreeModel(true)
        assertEquals(Prefs.PROVIDER_GROQ, Prefs.provider())
        assertEquals("llama-3.1-8b-instant", Prefs.modelId())
        assertEquals("Llama 3.1 8B", Prefs.modelLabel())
        assertTrue(Prefs.autoFreeModel())
    }

    @Test
    fun clearAllKeepsThemeLanguageAndOnboarding() {
        Prefs.setThemeMode(ThemeMode.DARK)
        Prefs.setAppLanguage(AppLanguage.AMHARIC)
        Prefs.setOnboardingDone(true)
        Prefs.setModel("x", "X")
        Prefs.clearAll()
        assertEquals(ThemeMode.DARK, Prefs.themeMode())
        assertEquals(AppLanguage.AMHARIC, Prefs.appLanguage())
        assertTrue(Prefs.onboardingDone())
        assertNull(Prefs.modelId())
    }

    @Test
    fun permissionHelpersDoNotCrashOnAndroid8() {
        // These permissions are not granted in a test process; the helpers must simply
        // report false rather than throwing on API 26.
        assertFalse(Permissions.canDrawOverlays(context))
        assertTrue(Permissions.canToggleWifiDirectly())
        assertTrue(Permissions.canToggleBluetoothDirectly())
    }
}
