package com.flowlite.app.security

import com.flowlite.app.model.FlowSettings
import java.io.IOException

/**
 * Single enforcement point for the strict-offline switch.
 * Every outbound HTTP connection (model download, cloud STT, cloud Command Mode)
 * MUST call requireOnline() before opening a socket.
 */
object NetworkGuard {

    class StrictOfflineException(message: String = "Blocked by Strict Offline mode.") : IOException(message)

    fun requireOnline(settings: FlowSettings) {
        if (settings.strictOffline) {
            throw StrictOfflineException("Network blocked because Strict Offline mode is ON.")
        }
    }

    fun requireCloudTranscriptionAllowed(settings: FlowSettings, hasApiKey: Boolean) {
        requireOnline(settings)
        if (!settings.cloudTranscriptionEnabled) {
            throw IOException("Cloud transcription is turned OFF in Settings.")
        }
        if (!hasApiKey) {
            throw IOException("No cloud API key configured.")
        }
    }

    fun requireCloudCleanupAllowed(settings: FlowSettings, hasApiKey: Boolean) {
        requireOnline(settings)
        if (!settings.cloudCleanupEnabled) {
            throw IOException("Cloud AI cleanup is turned OFF in Settings.")
        }
        if (!hasApiKey) {
            throw IOException("No cloud API key configured.")
        }
    }

    fun normalizeHttpsBaseUrl(raw: String): String {
        val cleaned = raw.trim().trimEnd('/')
        require(cleaned.startsWith("https://") || cleaned.startsWith("http://127.0.0.1") || cleaned.startsWith("http://localhost")) {
            "Cloud endpoint must use https://"
        }
        return cleaned
    }
}
