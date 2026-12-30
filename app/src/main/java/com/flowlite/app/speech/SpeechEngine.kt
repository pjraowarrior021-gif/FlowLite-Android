package com.flowlite.app.speech

import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings

interface SpeechEngineListener {
    fun onEngineState(engineId: EngineId, listening: Boolean)
    fun onPartialText(text: String)
    fun onFinalText(
        rawText: String,
        durationMs: Long,
        stopToInsertMs: Long,
        engineId: EngineId
    )
    fun onRmsChanged(rmsdB: Float)
    fun onError(message: String)
}

/**
 * Unified interface implemented by:
 * 1) WhisperOfflineEngine (sherpa-onnx, default)
 * 2) AndroidSpeechEngine (built-in SpeechRecognizer, fallback)
 * 3) CloudOpenAiEngine (optional OpenAI-compatible, OFF by default)
 */
interface SpeechEngine {
    val id: EngineId
    fun isReady(settings: FlowSettings): Boolean
    fun warmUp(settings: FlowSettings)
    fun start(settings: FlowSettings, listener: SpeechEngineListener)
    fun stopAndCommit()
    fun cancel()
    fun isListening(): Boolean
    fun release()
}
