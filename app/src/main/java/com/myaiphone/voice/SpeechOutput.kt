package com.myaiphone.voice

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import java.util.Locale

/**
 * Text-to-speech with honest locale handling: Amharic is often not installed, so we
 * fall back to the device language and tell the caller when we could not speak.
 */
class SpeechOutput(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: Queued? = null
    private var requestedLanguage: String? = null

    var onSpeakingChanged: ((Boolean) -> Unit)? = null
    var onUnavailable: ((Boolean) -> Unit)? = null

    private data class Queued(val text: String, val language: String?)

    fun init() {
        if (tts != null) return
        val listener = TextToSpeech.OnInitListener { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                onUnavailable?.invoke(true)
                return@OnInitListener
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    onSpeakingChanged?.invoke(true)
                }

                override fun onDone(utteranceId: String?) {
                    onSpeakingChanged?.invoke(false)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    onSpeakingChanged?.invoke(false)
                }
            })
            pending?.let {
                pending = null
                speak(it.text, it.language)
            }
        }
        tts = TextToSpeech(context.applicationContext, listener)
    }

    fun speak(text: String, languageTag: String? = null) {
        if (!Prefs.ttsEnabled()) return
        init()
        if (tts == null || !ready) {
            pending = Queued(text, languageTag)
            return
        }
        val locale = localeFor(languageTag)
        val availability = tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        val chosen = if (availability >= TextToSpeech.LANG_AVAILABLE) locale else Locale.getDefault()
        if (availability < TextToSpeech.LANG_AVAILABLE && languageTag?.startsWith("am") == true) {
            // Amharic voice missing: still speak with the device voice rather than staying silent.
            Log.i("Amharic TTS voice unavailable; using device language")
        }
        tts?.language = chosen
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            android.os.Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC) }
        } else null
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, mode, "myai_${System.currentTimeMillis()}")
    }

    fun stop() {
        runCatching { tts?.stop() }
        onSpeakingChanged?.invoke(false)
    }

    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    private fun localeFor(tag: String?): Locale = when {
        tag == null -> Locale.getDefault()
        tag.startsWith("am") -> Locale.forLanguageTag("am-ET")
        else -> Locale.forLanguageTag(tag)
    }
}
