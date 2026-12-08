package com.vee.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

// Listens in-app (no Google popup) and speaks with the phone's voice engine.
// All callbacks arrive on the main thread.
//
// Flow: when she hears you, onHeard() fires and she stops listening. The caller
// must then call speak() (or setBusy(false)) to let her listen again.
class VeeVoice(
    private val context: Context,
    private val onHeard: (String) -> Unit,
    private val onListening: (Boolean) -> Unit,
    private val onSpeaking: (Boolean) -> Unit,
    private val onProblem: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var wantListening = false
    private var busy = false
    private var pendingDone: (() -> Unit)? = null
    private var speakToken = 0

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setPitch(1.05f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        main.post { onSpeaking(true) }
                    }

                    override fun onDone(utteranceId: String?) {
                        val token = utteranceId?.removePrefix("vee_")?.toIntOrNull() ?: -1
                        main.post { finishSpeaking(token) }
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        val token = utteranceId?.removePrefix("vee_")?.toIntOrNull() ?: -1
                        main.post { finishSpeaking(token) }
                    }
                })
                ttsReady = true
            } else {
                main.post { onProblem("My voice engine failed to start. Check Text-to-speech in phone settings.") }
            }
        }
    }

    fun speak(text: String, onDone: () -> Unit = {}) {
        main.post {
            stopRecognizer()
            onListening(false)
            busy = true
            pendingDone = onDone
            val token = ++speakToken
            val result = if (ttsReady) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vee_$token")
            } else {
                null
            }
            if (result != TextToSpeech.SUCCESS) {
                onProblem("I couldn't speak. Check the phone's text-to-speech settings and the volume.")
                finishSpeaking(token)
                return@post
            }
            // Safety net: never stay stuck if the engine goes quiet
            main.postDelayed({ finishSpeaking(token) }, 5000L + text.length * 110L)
        }
    }

    private fun finishSpeaking(token: Int) {
        if (token != speakToken) return
        speakToken++
        onSpeaking(false)
        busy = false
        val done = pendingDone
        pendingDone = null
        done?.invoke()
        if (wantListening) main.postDelayed({ beginListening() }, 400)
    }

    fun startListening() {
        main.post {
            wantListening = true
            if (!busy) beginListening()
        }
    }

    fun stopListening() {
        main.post {
            wantListening = false
            stopRecognizer()
            onListening(false)
        }
    }

    // Use while thinking, so she doesn't listen to herself or to background noise
    fun setBusy(value: Boolean) {
        main.post {
            busy = value
            if (value) {
                stopRecognizer()
                onListening(false)
            } else if (wantListening) {
                beginListening()
            }
        }
    }

    fun isWantingToListen() = wantListening

    private fun scheduleRestart(delayMs: Long) {
        main.postDelayed({ if (wantListening && !busy) beginListening() }, delayMs)
    }

    private fun beginListening() {
        if (!wantListening || busy) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            wantListening = false
            onProblem("Speech recognition isn't available on this phone.")
            return
        }
        stopRecognizer()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { onListening(true) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                onListening(false)
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        wantListening = false
                        onProblem("I need microphone permission.")
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scheduleRestart(1200)
                    else -> scheduleRestart(500)
                }
            }

            override fun onResults(results: Bundle?) {
                onListening(false)
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim()
                if (!text.isNullOrEmpty()) {
                    busy = true
                    stopRecognizer()
                    onHeard(text)
                } else {
                    scheduleRestart(400)
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        try {
            r.startListening(intent)
        } catch (_: Exception) {
            onProblem("I couldn't start listening.")
            scheduleRestart(1500)
        }
    }

    private fun stopRecognizer() {
        val r = recognizer
        recognizer = null
        if (r != null) {
            try { r.cancel() } catch (_: Exception) {}
            try { r.destroy() } catch (_: Exception) {}
        }
    }

    fun shutdown() {
        wantListening = false
        busy = false
        speakToken++
        main.removeCallbacksAndMessages(null)
        stopRecognizer()
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }
}
