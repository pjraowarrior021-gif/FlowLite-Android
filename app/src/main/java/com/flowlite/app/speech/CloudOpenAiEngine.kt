package com.flowlite.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.security.NetworkGuard
import com.flowlite.app.security.SecretVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional OpenAI-compatible cloud transcription & Command Mode rewrite client.
 * - OFF by default.
 * - API key read exclusively from hardware-backed Android Keystore (SecretVault).
 * - Every request passes through NetworkGuard honoring the strict-offline switch.
 * - Audio is kept strictly in memory and discarded after the call.
 */
class CloudOpenAiEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val vault: SecretVault
) : SpeechEngine {

    override val id: EngineId = EngineId.CLOUD_OPENAI

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "FlowLite-CloudWorker") }
    private val recorder = AudioPcmRecorder(16_000, 300)
    private val listening = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private var sessionStartMs = 0L
    private var activeSettings = FlowSettings()
    private var activeListener: SpeechEngineListener? = null

    override fun isReady(settings: FlowSettings): Boolean =
        !settings.strictOffline && settings.cloudTranscriptionEnabled && vault.hasCloudApiKey()

    override fun warmUp(settings: FlowSettings) = Unit

    override fun start(settings: FlowSettings, listener: SpeechEngineListener) {
        activeSettings = settings
        activeListener = listener
        cancelled.set(false)
        try {
            NetworkGuard.requireCloudTranscriptionAllowed(settings, vault.hasCloudApiKey())
        } catch (e: Exception) {
            listener.onError(e.message ?: "Cloud engine disabled.")
            return
        }

        val detector = if (settings.autoStopOnPause) {
            VoiceAutoStopDetector(
                pauseTimeoutMs = if (settings.whisperQuietMode) settings.pauseTimeoutMs.coerceAtLeast(2200L) else settings.pauseTimeoutMs,
                quietMode = settings.whisperQuietMode
            )
        } else null

        val ok = recorder.start(
            onRmsDb = { db -> mainHandler.post { listener.onRmsChanged(db) } },
            onError = { msg -> mainHandler.post { listener.onError(msg) } },
            onFrameRms = detector?.let { d ->
                { rms, frameMs ->
                    if (d.onFrame(rms, frameMs) && listening.get() && !cancelled.get()) {
                        mainHandler.post { stopAndCommit() }
                    }
                }
            }
        )
        if (!ok) return

        sessionStartMs = SystemClock.elapsedRealtime()
        listening.set(true)
        listener.onEngineState(id, true)
    }

    override fun stopAndCommit() {
        if (!listening.getAndSet(false)) return
        val stopClockMs = SystemClock.elapsedRealtime()
        val durationMs = (stopClockMs - sessionStartMs).coerceAtLeast(200L)
        val samples = recorder.stopAndDrain()
        val listener = activeListener
        val settings = activeSettings
        mainHandler.post { listener?.onEngineState(id, false) }

        if (samples.size < 1600 || cancelled.get()) return

        worker.execute {
            try {
                NetworkGuard.requireCloudTranscriptionAllowed(settings, vault.hasCloudApiKey())
                val apiKey = vault.getCloudApiKey() ?: throw IllegalStateException("Missing API key")
                val wav = AudioPcmRecorder.encodeWav16kMono(samples)
                val text = postMultipartTranscription(settings, apiKey, wav)
                val latency = (SystemClock.elapsedRealtime() - stopClockMs).coerceAtLeast(1L)
                if (!cancelled.get() && text.isNotBlank()) {
                    mainHandler.post { listener?.onFinalText(text.trim(), durationMs, latency, id) }
                }
            } catch (e: Exception) {
                mainHandler.post { listener?.onError(e.message ?: "Cloud transcription failed.") }
            }
        }
    }

    override fun cancel() {
        cancelled.set(true)
        val was = listening.getAndSet(false)
        recorder.cancelAndDiscard()
        if (was) {
            mainHandler.post { activeListener?.onEngineState(id, false) }
        }
    }

    override fun isListening(): Boolean = listening.get()

    override fun release() {
        cancel()
    }

    private fun postMultipartTranscription(
        settings: FlowSettings,
        apiKey: String,
        wavBytes: ByteArray
    ): String {
        val base = NetworkGuard.normalizeHttpsBaseUrl(settings.cloudBaseUrl)
        val endpoint = "$base/audio/transcriptions"
        val boundary = "----FlowLiteBoundary${UUID.randomUUID()}"
        val lang = settings.languageTag.substringBefore('-').lowercase().ifBlank { "en" }

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        return try {
            val body = ByteArrayOutputStream()
            fun field(name: String, value: String) {
                body.write("--$boundary\r\n".toByteArray())
                body.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                body.write("$value\r\n".toByteArray())
            }
            field("model", settings.cloudTranscriptionModel)
            field("language", lang)
            body.write("--$boundary\r\n".toByteArray())
            body.write("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n".toByteArray())
            body.write("Content-Type: audio/wav\r\n\r\n".toByteArray())
            body.write(wavBytes)
            body.write("\r\n--$boundary--\r\n".toByteArray())

            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Cloud HTTP $code")
            }
            JSONObject(resp).optString("text", "")
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Optional free-form Command Mode rewrite (only when cloudCleanupEnabled && !strictOffline).
     */
    fun rewriteAsync(
        settings: FlowSettings,
        inputText: String,
        instruction: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        worker.execute {
            try {
                NetworkGuard.requireCloudCleanupAllowed(settings, vault.hasCloudApiKey())
                val apiKey = vault.getCloudApiKey() ?: throw IllegalStateException("Missing API key")
                val base = NetworkGuard.normalizeHttpsBaseUrl(settings.cloudBaseUrl)
                val conn = (URL("$base/chat/completions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("Authorization", "Bearer $apiKey")
                    setRequestProperty("Content-Type", "application/json")
                }
                try {
                    val payload = JSONObject().apply {
                        put("model", settings.cloudCleanupModel)
                        put("temperature", 0.2)
                        put(
                            "messages",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("role", "system")
                                        .put("content", "Edit the user's dictated text according to their instruction. Return ONLY the edited text.")
                                )
                                .put(
                                    JSONObject()
                                        .put("role", "user")
                                        .put("content", "Instruction: $instruction\n\nText:\n$inputText")
                                )
                        )
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                        it.write(payload.toString())
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) throw IllegalStateException("Cloud HTTP $code")
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    val content = JSONObject(resp)
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message")
                        .optString("content", "")
                        .trim()
                    if (content.isNotEmpty()) {
                        mainHandler.post { onResult(content) }
                    } else {
                        mainHandler.post { onError("Empty rewrite returned.") }
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                mainHandler.post { onError(e.message ?: "Cloud rewrite failed.") }
            }
        }
    }
}
