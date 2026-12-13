package com.myaiphone.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android 8.1 configuration smoke test for the settings layer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27])
class PrefsApi27Test {

    @Test
    fun settingsWorkOnApi27() {
        Prefs.init(ApplicationProvider.getApplicationContext<Context>())
        Prefs.setVoiceLanguage(VoiceLanguage.AMHARIC)
        Prefs.setTtsEnabled(true)
        assertEquals(VoiceLanguage.AMHARIC, Prefs.voiceLanguage())
        assertTrue(Prefs.ttsEnabled())
        assertEquals("Android 8.1", "Android ${android.os.Build.VERSION.RELEASE}")
    }
}
