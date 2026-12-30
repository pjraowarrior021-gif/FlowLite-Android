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
    private val coordinator = StopCommitCoordinator(StopCommitCoordinator.DEFAULT_STOP_TIMEOUT_MS)
    private var recognizer: SpeechRecognizer? = null
    private var sessionStartMs = 0L
    private var pendingStopDurationMs = 0L
    private var activeSettings = FlowSettings()

    private val maxSessionRunnable = Runnable {
        if (coordinator.state == StopCommitCoordinator.State.LISTENING) stopAndCommit()
    }

    private val stopTimeoutRunnable = Runnable {
        val text = coordinator.onStopTimeout()
        if (text != null) {
            finalizeCommit(text)
        }
    }

    fun start(settings: FlowSettings) {
        activeSettings = settings
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onError("No system speech recognizer available on this device.")
            return
        }
        mainHandler.post {
            mainHandler.removeCallbacks(stopTimeoutRunnable)
            coordinator.onStart()
            sessionStartMs = System.currentTimeMillis()
            pendingStopDurationMs = 0L
            listener.onListeningStateChanged(true)
            mainHandler.removeCallbacks(maxSessionRunnable)
            mainHandler.postDelayed(maxSessionRunnable, settings.maxSessionSeconds * 1000L)
            createAndListen()
        }
    }

    fun stopAndCommit() {
        mainHandler.post {
            if (!coordinator.requestStop()) return@post
            mainHandler.removeCallbacks(maxSessionRunnable)
            pendingStopDurationMs = (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(500L)
            listener.onListeningStateChanged(false)
            // Keep recognizer alive so final onResults() can arrive before destroyRecognizer().
            runCatching { recognizer?.stopListening() }
            mainHandler.removeCallbacks(stopTimeoutRunnable)
            mainHandler.postDelayed(stopTimeoutRunnable, coordinator.stopTimeoutMs)
        }
    }

    fun cancel() {
        mainHandler.post {
            coordinator.cancel()
            mainHandler.removeCallbacks(maxSessionRunnable)
            mainHandler.removeCallbacks(stopTimeoutRunnable)
            runCatching { recognizer?.cancel() }
            destroyRecognizer()
            listener.onListeningStateChanged(false)
        }
    }

    fun isListening(): Boolean = coordinator.state == StopCommitCoordinator.State.LISTENING

    private fun finalizeCommit(combined: String) {
        mainHandler.removeCallbacks(stopTimeoutRunnable)
        val duration = pendingStopDurationMs.takeIf { it > 0L }
            ?: (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(500L)
        pendingStopDurationMs = 0L
        destroyRecognizer()
        if (combined.isNotEmpty()) {
            listener.onFinalTranscript(combined, duration)
        }
    }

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
                    coordinator.onPartial(partial)
                    val preview = coordinator.currentPreview(partial)
                    if (preview.isNotEmpty()) {
                        listener.onPartialTranscript(preview)
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                val segment = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                val committed = coordinator.onFinalSegment(segment)
                if (committed != null) {
                    finalizeCommit(committed)
                    return
                }
                if (coordinator.state == StopCommitCoordinator.State.LISTENING) {
                    val hasSegments = coordinator.currentPreview("").isNotEmpty()
                    if (activeSettings.autoStopOnPause && hasSegments) {
                        stopAndCommit()
                    } else {
                        mainHandler.postDelayed({
                            if (coordinator.state == StopCommitCoordinator.State.LISTENING) createAndListen()
                        }, 120L)
                    }
                }
            }

            override fun onError(error: Int) {
                if (coordinator.state == StopCommitCoordinator.State.WAITING_FINAL) {
                    val committed = coordinator.onErrorWhileWaiting()
                    if (committed != null) {
                        finalizeCommit(committed)
                    }
                    return
                }
                if (coordinator.state != StopCommitCoordinator.State.LISTENING) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        val hasSegments = coordinator.currentPreview("").isNotEmpty()
                        if (activeSettings.autoStopOnPause && hasSegments) {
                            stopAndCommit()
                        } else {
                            mainHandler.postDelayed({
                                if (coordinator.state == StopCommitCoordinator.State.LISTENING) createAndListen()
                            }, 180L)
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
