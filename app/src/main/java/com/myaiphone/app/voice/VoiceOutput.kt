package com.myaiphone.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Optional text-to-speech. Amharic support depends on the device's installed voice data. */
class VoiceOutput(context: Context) : TextToSpeech.OnInitListener {
    private val app = context.applicationContext
    private val ready = AtomicBoolean(false)
    @Volatile private var engine: TextToSpeech? = null

    init { engine = TextToSpeech(app, this) }

    override fun onInit(status: Int) {
        ready.set(status == TextToSpeech.SUCCESS)
    }

    fun speak(text: String, language: String) {
        if (!ready.get() || text.isBlank()) return
        val tts = engine ?: return
        val requested = Locale.forLanguageTag(if (language == "am") "am-ET" else "en-US")
        try {
            val availability = tts.isLanguageAvailable(requested)
            if (availability >= TextToSpeech.LANG_AVAILABLE) tts.language = requested
            else tts.language = Locale.getDefault()
            tts.speak(text.take(4000), TextToSpeech.QUEUE_FLUSH, null, "my-ai-phone-response")
        } catch (_: Exception) { }
    }

    fun stop() { try { engine?.stop() } catch (_: Exception) { } }
    fun shutdown() { ready.set(false); try { engine?.shutdown() } catch (_: Exception) { }; engine = null }
}
