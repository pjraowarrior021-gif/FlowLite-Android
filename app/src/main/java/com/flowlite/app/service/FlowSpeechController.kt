package com.flowlite.app.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.flowlite.app.model.FlowSettings

/**
 * Continuous wrapper around Android's built-in SpeechRecognizer.
 * - Zero bundled AI models.
 * - Prefers on-device speech recognition when available & enabled.
 * - Automatically restarts across brief pauses until user stops or maxSessionSeconds hits.
 * - Whisper Quiet Mode increases silence-length tolerances so soft speech isn't cut off early.
 */
class FlowSpeechController(
    private val context: Context,
    private val listener: Callback
) {

    interface Callback {
        fun onListeningStateChanged(listening: Boolean)
        fun onPartialTranscript(text: String)
        fun onFinalTranscript(rawText: String, durationMs: Long)
        fun onRmsChanged(rmsdB: Float)
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isActiveSession = false
    private var sessionStartMs = 0L
    private var accumulatedSegments = mutableListOf<String>()
    private var activeSettings = FlowSettings()

    private val maxSessionRunnable = Runnable {
        if (isActiveSession) stopAndCommit()
    }

    fun start(settings: FlowSettings) {
        activeSettings = settings
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onError("No system speech recognizer available on this device.")
            return
        }
        mainHandler.post {
            accumulatedSegments.clear()
            sessionStartMs = System.currentTimeMillis()
            isActiveSession = true
            listener.onListeningStateChanged(true)
            mainHandler.removeCallbacks(maxSessionRunnable)
            mainHandler.postDelayed(maxSessionRunnable, settings.maxSessionSeconds * 1000L)
            createAndListen()
        }
    }

    fun stopAndCommit() {
        mainHandler.post {
            if (!isActiveSession) return@post
            isActiveSession = false
            mainHandler.removeCallbacks(maxSessionRunnable)
            runCatching { recognizer?.stopListening() }
            val duration = (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(500L)
            val combined = accumulatedSegments.joinToString(" ").trim()
            accumulatedSegments.clear()
            listener.onListeningStateChanged(false)
            destroyRecognizer()
            if (combined.isNotEmpty()) {
                listener.onFinalTranscript(combined, duration)
            }
        }
    }

    fun cancel() {
        mainHandler.post {
            isActiveSession = false
            mainHandler.removeCallbacks(maxSessionRunnable)
            accumulatedSegments.clear()
            runCatching { recognizer?.cancel() }
            destroyRecognizer()
            listener.onListeningStateChanged(false)
        }
    }

    fun isListening(): Boolean = isActiveSession

    private fun createAndListen() {
        destroyRecognizer()
        val canUseOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

        val rec = when {
            activeSettings.strictOffline && !canUseOnDevice -> {
                listener.onError("Blocked by Strict Offline: on-device system recognizer is unavailable. Download a Whisper model instead.")
                cancel()
                return
            }
            (activeSettings.strictOffline || activeSettings.preferOffline) && canUseOnDevice -> {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            }
            else -> {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        }
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onRmsChanged(rmsdB: Float) {
                listener.onRmsChanged(rmsdB)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    val preview = (accumulatedSegments + partial).joinToString(" ")
                    listener.onPartialTranscript(preview)
                }
            }

            override fun onResults(results: Bundle?) {
                val segment = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (segment.isNotEmpty()) {
                    accumulatedSegments.add(segment)
                }
                if (isActiveSession) {
                    if (activeSettings.autoStopOnPause && accumulatedSegments.isNotEmpty()) {
                        stopAndCommit()
                    } else {
                        mainHandler.postDelayed({ if (isActiveSession) createAndListen() }, 120L)
                    }
                }
            }

            override fun onError(error: Int) {
                if (!isActiveSession) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        if (activeSettings.autoStopOnPause && accumulatedSegments.isNotEmpty()) {
                            stopAndCommit()
                        } else {
                            mainHandler.postDelayed({ if (isActiveSession) createAndListen() }, 180L)
                        }
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        listener.onError("Microphone permission required.")
                        cancel()
                    }
                    else -> {
                        stopAndCommit()
                        listener.onError("Speech engine paused (code $error).")
                    }
                }
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeSettings.languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, activeSettings.preferOffline || activeSettings.strictOffline)
            val silenceMs = when {
                activeSettings.autoStopOnPause && activeSettings.whisperQuietMode -> activeSettings.pauseTimeoutMs.coerceAtLeast(2200L)
                activeSettings.autoStopOnPause -> activeSettings.pauseTimeoutMs
                activeSettings.whisperQuietMode -> 4500L
                else -> 2200L
            }
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, if (activeSettings.whisperQuietMode) 800L else 400L)
        }
        runCatching { rec.startListening(intent) }.onFailure {
            listener.onError("Could not start speech recognition.")
            cancel()
        }
    }

    private fun destroyRecognizer() {
        runCatching { recognizer?.destroy() }
        recognizer = null
    }
}
