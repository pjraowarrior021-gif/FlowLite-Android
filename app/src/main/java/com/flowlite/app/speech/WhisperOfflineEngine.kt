package com.flowlite.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Default offline speech engine powered by sherpa-onnx Whisper (int8).
 * v3.1 fixes:
 * - Silence-based AudioChunker so recordings > 30 s never lose words.
 * - Atomic sessionEpoch cancels/skips queued partial decodes immediately on stop.
 * - Respects enableLivePartials setting (can disable partials completely).
 * - Partials decode only the latest 10 s window so long recordings stay responsive.
 * - Uses separate single-thread executor for partials vs final decode priority check.
 */
class WhisperOfflineEngine(
    context: Context,
    private val modelManager: ModelManager
) : SpeechEngine {

    override val id: EngineId = EngineId.WHISPER_OFFLINE

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FlowLite-WhisperWorker")
    }
    private val recorder = AudioPcmRecorder(16_000, 300)
    private val appContext = context.applicationContext

    private var recognizer: OfflineRecognizer? = null
    private var loadedModelId: String? = null
    private var loadedLanguage: String? = null

    private val listening = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)
    private var sessionStartMs = 0L
    private var activeListener: SpeechEngineListener? = null
    private var activeSettings = FlowSettings()

    private val partialRunnable = object : Runnable {
        override fun run() {
            if (!listening.get() || cancelled.get() || stopRequested.get()) return
            if (!activeSettings.enableLivePartials) return

            val myEpoch = sessionEpoch.get()
            val allSamples = recorder.snapshotSamples()
            // Wait for at least 1.4 s of audio before first partial
            if (allSamples.size >= 16_000 * 14 / 10) {
                // Only decode latest 10 s tail window so partials stay fast on 60 s clips
                val maxPartialSamples = 16_000 * 10
                val tail = if (allSamples.size > maxPartialSamples) {
                    allSamples.copyOfRange(allSamples.size - maxPartialSamples, allSamples.size)
                } else allSamples

                worker.execute {
                    // Bail out immediately if stop or cancel was triggered while queued
                    if (sessionEpoch.get() != myEpoch || !listening.get() || cancelled.get() || stopRequested.get()) {
                        return@execute
                    }
                    val partial = decodeSingleChunk(tail, activeSettings)
                    if (!partial.isNullOrBlank() &&
                        sessionEpoch.get() == myEpoch &&
                        listening.get() &&
                        !cancelled.get() &&
                        !stopRequested.get()
                    ) {
                        mainHandler.post { activeListener?.onPartialText(partial) }
                    }
                }
            }
            mainHandler.postDelayed(this, 2400L)
        }
    }

    override fun isReady(settings: FlowSettings): Boolean {
        val modelId = modelManager.selectModelForLanguage(settings, settings.languageTag)
        return modelManager.isModelInstalled(modelId)
    }

    override fun warmUp(settings: FlowSettings) {
        val modelId = modelManager.selectModelForLanguage(settings, settings.languageTag)
        val lang = languageCode(settings.languageTag)
        if (!modelManager.isModelInstalled(modelId)) return
        worker.execute { ensureLoaded(modelId, lang) }
    }

    override fun start(settings: FlowSettings, listener: SpeechEngineListener) {
        activeSettings = settings
        activeListener = listener
        cancelled.set(false)
        stopRequested.set(false)
        sessionEpoch.incrementAndGet()

        val modelId = modelManager.selectModelForLanguage(settings, settings.languageTag)
        if (!modelManager.isModelInstalled(modelId)) {
            listener.onError("Whisper model not downloaded yet. Open Models tab or use fallback.")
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

        val lang = languageCode(settings.languageTag)
        worker.execute { ensureLoaded(modelId, lang) }
        if (settings.enableLivePartials) {
            mainHandler.postDelayed(partialRunnable, 2400L)
        }
    }

    override fun stopAndCommit() {
        if (!listening.getAndSet(false)) return
        stopRequested.set(true)
        val finalEpoch = sessionEpoch.incrementAndGet() // invalidates all queued partial decodes
        mainHandler.removeCallbacks(partialRunnable)

        val stopClockMs = SystemClock.elapsedRealtime()
        val durationMs = (stopClockMs - sessionStartMs).coerceAtLeast(200L)
        val samples = recorder.stopAndDrain()
        val listener = activeListener
        val settings = activeSettings

        mainHandler.post { listener?.onEngineState(id, false) }
        if (samples.size < 1600 || cancelled.get()) return

        worker.execute {
            if (cancelled.get() || sessionEpoch.get() != finalEpoch) return@execute
            val chunks = AudioChunker.chunk(samples, sampleRate = 16_000)
            val sb = StringBuilder()
            for (chunk in chunks) {
                if (cancelled.get() || sessionEpoch.get() != finalEpoch) return@execute
                val piece = decodeSingleChunk(chunk, settings)?.trim().orEmpty()
                if (piece.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(piece)
                }
            }
            val text = sb.toString().trim()
            val stopToInsertMs = (SystemClock.elapsedRealtime() - stopClockMs).coerceAtLeast(1L)
            if (!cancelled.get() && sessionEpoch.get() == finalEpoch && text.isNotEmpty()) {
                mainHandler.post { listener?.onFinalText(text, durationMs, stopToInsertMs, id) }
            }
        }
    }

    override fun cancel() {
        cancelled.set(true)
        stopRequested.set(true)
        sessionEpoch.incrementAndGet() // invalidates any in-flight/queued partials & finals
        val wasListening = listening.getAndSet(false)
        mainHandler.removeCallbacks(partialRunnable)
        recorder.cancelAndDiscard()
        if (wasListening) {
            mainHandler.post { activeListener?.onEngineState(id, false) }
        }
    }

    override fun isListening(): Boolean = listening.get()

    override fun release() {
        cancel()
        worker.execute {
            runCatching { recognizer?.release() }
            recognizer = null
            loadedModelId = null
            loadedLanguage = null
        }
    }

    private fun ensureLoaded(modelId: String, lang: String): Boolean {
        if (recognizer != null && loadedModelId == modelId && loadedLanguage == lang) {
            return true
        }
        val paths = modelManager.resolvePaths(modelId) ?: return false
        runCatching { recognizer?.release() }
        recognizer = null

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val whisperConfig = OfflineWhisperModelConfig(
            encoder = paths.first,
            decoder = paths.second,
            language = lang,
            task = "transcribe",
            tailPaddings = -1
        )
        val modelConfig = OfflineModelConfig(
            whisper = whisperConfig,
            tokens = paths.third,
            numThreads = threads,
            debug = false,
            provider = "cpu"
        )
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = modelConfig
        )
        return runCatching {
            recognizer = OfflineRecognizer(assetManager = null, config = config)
            loadedModelId = modelId
            loadedLanguage = lang
            true
        }.getOrElse {
            mainHandler.post { activeListener?.onError("Failed to load Whisper model.") }
            false
        }
    }

    private fun decodeSingleChunk(samples: FloatArray, settings: FlowSettings): String? {
        val modelId = modelManager.selectModelForLanguage(settings, settings.languageTag)
        val lang = languageCode(settings.languageTag)
        if (!ensureLoaded(modelId, lang)) return null
        val rec = recognizer ?: return null
        return runCatching {
            val stream = rec.createStream()
            stream.acceptWaveform(samples, 16_000)
            rec.decode(stream)
            val txt = rec.getResult(stream).text
            stream.release()
            txt
        }.getOrNull()
    }

    private fun languageCode(tag: String): String =
        tag.substringBefore('-').lowercase().ifBlank { "en" }
}
