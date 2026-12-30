package com.flowlite.app.speech

import android.content.Context
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.security.SecretVault

/**
 * Selects and manages the active SpeechEngine:
 * 1) WHISPER_OFFLINE (default) when model for active language is installed.
 * 2) ANDROID_SPEECH (automatic fallback until a Whisper model is downloaded).
 * 3) CLOUD_OPENAI (only when explicitly enabled AND strictOffline == false AND API key set).
 */
class EngineRouter(
    context: Context,
    val modelManager: ModelManager = ModelManager(context),
    val vault: SecretVault = SecretVault(context)
) {
    val whisperEngine = WhisperOfflineEngine(context, modelManager)
    val androidEngine = AndroidSpeechEngine(context)
    val cloudEngine = CloudOpenAiEngine(context, vault)

    private var activeEngine: SpeechEngine? = null

    fun resolveEngine(settings: FlowSettings): Pair<SpeechEngine, String?> {
        return when (settings.preferredEngine) {
            EngineId.WHISPER_OFFLINE -> {
                if (whisperEngine.isReady(settings)) {
                    whisperEngine to null
                } else {
                    androidEngine to "Whisper model not downloaded — using Android fallback"
                }
            }
            EngineId.CLOUD_OPENAI -> {
                if (cloudEngine.isReady(settings)) {
                    cloudEngine to null
                } else if (whisperEngine.isReady(settings)) {
                    whisperEngine to "Cloud unavailable/offline — using Whisper offline"
                } else {
                    androidEngine to "Cloud unavailable/offline — using Android fallback"
                }
            }
            EngineId.ANDROID_SPEECH -> androidEngine to null
        }
    }

    fun cycleEngine(current: EngineId, settings: FlowSettings): EngineId {
        val candidates = mutableListOf(EngineId.WHISPER_OFFLINE, EngineId.ANDROID_SPEECH)
        if (!settings.strictOffline && settings.cloudTranscriptionEnabled && vault.hasCloudApiKey()) {
            candidates.add(EngineId.CLOUD_OPENAI)
        }
        val idx = candidates.indexOf(current)
        return candidates[(idx + 1) % candidates.size]
    }

    fun warmUp(settings: FlowSettings) {
        val (engine, _) = resolveEngine(settings)
        engine.warmUp(settings)
    }

    fun start(settings: FlowSettings, listener: SpeechEngineListener): Pair<EngineId, String?> {
        stopActiveSilently()
        val (engine, fallbackNote) = resolveEngine(settings)
        activeEngine = engine
        engine.start(settings, listener)
        return engine.id to fallbackNote
    }

    fun stopAndCommit() {
        activeEngine?.stopAndCommit()
    }

    fun cancel() {
        activeEngine?.cancel()
        activeEngine = null
    }

    fun isListening(): Boolean = activeEngine?.isListening() == true

    fun releaseAll() {
        whisperEngine.release()
        androidEngine.release()
        cloudEngine.release()
        activeEngine = null
    }

    private fun stopActiveSilently() {
        activeEngine?.cancel()
        activeEngine = null
    }
}
