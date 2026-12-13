package com.myaiphone.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import com.myaiphone.core.VoiceLanguage
import java.util.Locale

enum class SpeechFailure {
    UNAVAILABLE,
    LANGUAGE_UNSUPPORTED,
    PERMISSION,
    NO_MATCH,
    NETWORK,
    BUSY,
    CANCELLED,
    UNKNOWN
}

/**
 * Thin, defensive wrapper around Android's SpeechRecognizer (Google voice-to-text on
 * most phones). It never records audio by itself and stops the moment the user stops
 * listening.
 */
class SpeechInput(private val context: Context) {

    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var active = false

    var onPartial: ((String) -> Unit)? = null
    var onResult: ((String) -> Unit)? = null
    var onFailure: ((SpeechFailure, Int) -> Unit)? = null
    var onRmsChanged: ((Float) -> Unit)? = null
    var onListeningChanged: ((Boolean) -> Unit)? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(language: VoiceLanguage = Prefs.voiceLanguage()) {
        if (!isAvailable()) {
            onFailure?.invoke(SpeechFailure.UNAVAILABLE, -1)
            return
        }
        if (active) stop()
        active = true

        val tag = resolveLanguage(language)
        if (tag == null) {
            active = false
            onFailure?.invoke(SpeechFailure.LANGUAGE_UNSUPPORTED, -1)
            return
        }

        main.post {
            try {
                recognizer?.destroy()
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                    startListening(buildIntent(tag))
                }
                onListeningChanged?.invoke(true)
            } catch (t: Throwable) {
                Log.w("SpeechRecognizer failed to start", t)
                active = false
                onListeningChanged?.invoke(false)
                onFailure?.invoke(SpeechFailure.UNKNOWN, -1)
            }
        }
    }

    fun stop() {
        active = false
        main.post {
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.cancel() }
            onListeningChanged?.invoke(false)
        }
    }

    fun destroy() {
        active = false
        main.post {
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
        onPartial = null
        onResult = null
        onFailure = null
        onListeningChanged = null
    }

    private fun buildIntent(languageTag: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
        }

    /**
     * Resolves the language for this attempt. AUTO prefers Amharic when the installed
     * speech service advertises it, otherwise the device language. Returns null when
     * the requested language is definitely not supported.
     */
    private fun resolveLanguage(language: VoiceLanguage): String? {
        val supported = supportedLanguages()
        return when (language) {
            VoiceLanguage.ENGLISH -> {
                if (supported.isEmpty() || supported.any { it.startsWith("en") }) "en-US" else "en-US"
            }
            VoiceLanguage.AMHARIC -> {
                if (supported.isNotEmpty() && supported.none { it.startsWith("am") }) null else "am-ET"
            }
            VoiceLanguage.AUTO -> {
                val device = Locale.getDefault()
                val am = supported.any { it.startsWith("am") }
                if (am && device.language != "en") "am-ET"
                else if (supported.isEmpty() || supported.any { it.startsWith(device.language) }) {
                    if (device.language == "am") "am-ET" else device.toLanguageTag()
                } else "en-US"
            }
        }
    }

    /** Query the installed speech service for the languages it claims to support. */
    private fun supportedLanguages(): List<String> {
        val result = mutableListOf<String>()
        val done = Object()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                @Suppress("DEPRECATION")
                val list = intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES)
                if (list != null) result.addAll(list)
                synchronized(done) { done.notifyAll() }
            }
        }
        val filter = IntentFilter(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        } catch (t: Throwable) {
            Log.w("Language query unavailable", t)
            return emptyList()
        }
        try {
            context.sendOrderedBroadcast(
                Intent(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS),
                null,
                receiver,
                null,
                android.app.Activity.RESULT_OK,
                null,
                null
            )
            synchronized(done) {
                // Short, bounded wait: a missing service must not freeze the caller.
                done.wait(500)
            }
        } catch (t: Throwable) {
            Log.w("Language broadcast failed", t)
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
        return result
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            onListeningChanged?.invoke(true)
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            onRmsChanged?.invoke(rmsdB)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            onListeningChanged?.invoke(false)
        }

        override fun onError(error: Int) {
            active = false
            onListeningChanged?.invoke(false)
            val failure = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechFailure.NO_MATCH
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechFailure.NETWORK
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechFailure.PERMISSION
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechFailure.BUSY
                SpeechRecognizer.ERROR_CLIENT -> SpeechFailure.CANCELLED
                else -> SpeechFailure.UNKNOWN
            }
            onFailure?.invoke(failure, error)
        }

        override fun onResults(results: Bundle?) {
            active = false
            onListeningChanged?.invoke(false)
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (text.isNullOrBlank()) onFailure?.invoke(SpeechFailure.NO_MATCH, -1)
            else onResult?.invoke(text)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) onPartial?.invoke(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
