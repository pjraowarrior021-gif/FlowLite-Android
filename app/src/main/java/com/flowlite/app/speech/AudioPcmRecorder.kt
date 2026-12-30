package com.flowlite.app.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Lightweight 16 kHz mono 16-bit PCM microphone recorder.
 * Buffers audio in memory only for the duration of an active dictation session
 * and zeroes/clears buffers immediately on cancel or commit.
 */
class AudioPcmRecorder(
    private val sampleRateHz: Int = 16_000,
    private val maxSeconds: Int = 300
) {
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null

    @Volatile
    private var running = false
    private val lock = Any()
    private var pcmFloatBuffer = ArrayList<Float>(sampleRateHz * 10)

    @SuppressLint("MissingPermission")
    fun start(
        onRmsDb: (Float) -> Unit,
        onError: (String) -> Unit,
        onFrameRms: ((rms: Float, frameDurationMs: Long) -> Unit)? = null
    ): Boolean {
        if (running) return true
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRateHz / 5)

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrElse {
            onError("Microphone initialization failed.")
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError("Microphone unavailable.")
            return false
        }

        synchronized(lock) { pcmFloatBuffer.clear() }
        audioRecord = recorder
        running = true
        recorder.startRecording()

        val maxSamples = sampleRateHz * maxSeconds
        recordThread = Thread {
            val shortBuf = ShortArray(1600) // 100ms chunks
            try {
                while (running) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    synchronized(lock) {
                        if (pcmFloatBuffer.size + read <= maxSamples) {
                            for (i in 0 until read) {
                                val f = shortBuf[i] / 32768.0f
                                pcmFloatBuffer.add(f)
                                sumSq += (f * f)
                            }
                        }
                    }
                    val rms = sqrt(sumSq / read.coerceAtLeast(1)).toFloat()
                    val db = if (rms > 1e-5f) (20.0 * log10(rms.toDouble()) + 50.0).toFloat().coerceIn(0f, 12f) else 0f
                    onRmsDb(db)
                    val frameMs = (read * 1000L) / sampleRateHz
                    onFrameRms?.invoke(rms, frameMs)
                }
            } catch (_: Throwable) {
                // Handled gracefully when stopped/cancelled
            }
        }.apply {
            name = "FlowLite-PcmRecorder"
            start()
        }
        return true
    }

    fun snapshotSamples(): FloatArray = synchronized(lock) {
        FloatArray(pcmFloatBuffer.size) { pcmFloatBuffer[it] }
    }

    fun stopAndDrain(): FloatArray {
        running = false
        val rec = audioRecord
        audioRecord = null
        runCatching { rec?.stop() }
        runCatching { recordThread?.join(400L) }
        recordThread = null
        runCatching { rec?.release() }
        return synchronized(lock) {
            val out = FloatArray(pcmFloatBuffer.size) { pcmFloatBuffer[it] }
            pcmFloatBuffer.clear()
            out
        }
    }

    fun cancelAndDiscard() {
        running = false
        val rec = audioRecord
        audioRecord = null
        runCatching { rec?.stop() }
        runCatching { recordThread?.join(300L) }
        recordThread = null
        runCatching { rec?.release() }
        synchronized(lock) { pcmFloatBuffer.clear() }
    }

    companion object {
        fun encodeWav16kMono(samples: FloatArray, sampleRateHz: Int = 16_000): ByteArray {
            val pcmBytes = samples.size * 2
            val out = ByteArrayOutputStream(44 + pcmBytes)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray())
            header.putInt(36 + pcmBytes)
            header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray())
            header.putInt(16) // PCM chunk size
            header.putShort(1) // PCM format
            header.putShort(1) // mono
            header.putInt(sampleRateHz)
            header.putInt(sampleRateHz * 2) // byte rate
            header.putShort(2) // block align
            header.putShort(16) // bits per sample
            header.put("data".toByteArray())
            header.putInt(pcmBytes)
            out.write(header.array())

            val pcm = ByteBuffer.allocate(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                pcm.putShort(clamped)
            }
            out.write(pcm.array())
            return out.toByteArray()
        }
    }
}
