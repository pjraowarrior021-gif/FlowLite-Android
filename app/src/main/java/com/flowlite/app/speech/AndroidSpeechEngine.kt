package com.flowlite.app.speech

import android.content.Context
import android.os.SystemClock
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.service.FlowSpeechController

/**
 * Fallback speech engine wrapping Android's built-in SpeechRecognizer.
 * Used automatically until an offline Whisper model is downloaded, or when selected manually.
 */
class AndroidSpeechEngine(
    context: Context
) : SpeechEngine {

    override val id: EngineId = EngineId.ANDROID_SPEECH

    private var activeListener: SpeechEngineListener? = null
    private var stopClockMs: Long = 0L

    private val controller = FlowSpeechController(
        context = context.applicationContext,
        listener = object : FlowSpeechController.Callback {
            override fun onListeningStateChanged(listening: Boolean) {
                if (!listening && stopClockMs == 0L) {
                    stopClockMs = SystemClock.elapsedRealtime()
                }
                activeListener?.onEngineState(id, listening)
            }

            override fun onPartialTranscript(text: String) {
                activeListener?.onPartialText(text)
            }

            override fun onFinalTranscript(rawText: String, durationMs: Long) {
                val latency = if (stopClockMs > 0L) {
                    (SystemClock.elapsedRealtime() - stopClockMs).coerceAtLeast(1L)
                } else 0L
                stopClockMs = 0L
                activeListener?.onFinalText(rawText, durationMs, latency, id)
            }

            override fun onRmsChanged(rmsdB: Float) {
                activeListener?.onRmsChanged(rmsdB)
            }

            override fun onError(message: String) {
                activeListener?.onError(message)
            }
        }
    )

    override fun isReady(settings: FlowSettings): Boolean = true

    override fun warmUp(settings: FlowSettings) = Unit

    override fun start(settings: FlowSettings, listener: SpeechEngineListener) {
        activeListener = listener
        stopClockMs = 0L
        controller.start(settings)
    }

    override fun stopAndCommit() {
        stopClockMs = SystemClock.elapsedRealtime()
        controller.stopAndCommit()
    }

    override fun cancel() {
        stopClockMs = 0L
        controller.cancel()
    }

    override fun isListening(): Boolean = controller.isListening()

    override fun release() {
        controller.cancel()
    }
}
