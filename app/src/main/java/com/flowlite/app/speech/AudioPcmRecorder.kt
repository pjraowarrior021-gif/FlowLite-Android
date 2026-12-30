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
    private var pcmBuffer = FloatArray(sampleRateHz * 10)
    private var pcmSize = 0
    private var maxDurationNotified = false

    @SuppressLint("MissingPermission")
    fun start(
        onRmsDb: (Float) -> Unit,
        onError: (String) -> Unit,
        onFrameRms: ((rms: Float, frameDurationMs: Long) -> Unit)? = null,
        onMaxDurationReached: (() -> Unit)? = null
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

        synchronized(lock) { clearBufferLocked() }
        maxDurationNotified = false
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
                    var hitLimitNow = false
                    synchronized(lock) {
                        val remaining = maxSamples - pcmSize
                        val toCopy = read.coerceAtMost(remaining.coerceAtLeast(0))
                        if (toCopy > 0) {
                            ensureCapacityLocked(pcmSize + toCopy, maxSamples)
                            for (i in 0 until toCopy) {
                                val f = shortBuf[i] / 32768.0f
                                pcmBuffer[pcmSize++] = f
                                sumSq += (f * f)
                            }
                        }
                        if (pcmSize >= maxSamples && !maxDurationNotified) {
                            maxDurationNotified = true
                            hitLimitNow = true
                        }
                    }
                    val rms = sqrt(sumSq / read.coerceAtLeast(1)).toFloat()
                    val db = if (rms > 1e-5f) (20.0 * log10(rms.toDouble()) + 50.0).toFloat().coerceIn(0f, 12f) else 0f
                    onRmsDb(db)
                    val frameMs = (read * 1000L) / sampleRateHz
                    onFrameRms?.invoke(rms, frameMs)
                    if (hitLimitNow) {
                        onMaxDurationReached?.invoke()
                    }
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

    private fun ensureCapacityLocked(needed: Int, maxSamples: Int) {
        if (needed <= pcmBuffer.size) return
        val newCap = maxOf(needed, pcmBuffer.size * 2).coerceAtMost(maxSamples)
        pcmBuffer = pcmBuffer.copyOf(newCap)
    }

    private fun clearBufferLocked() {
        pcmBuffer.fill(0f, 0, pcmSize)
        pcmSize = 0
    }

    fun snapshotSamples(): FloatArray = synchronized(lock) {
        pcmBuffer.copyOfRange(0, pcmSize)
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
            val out = pcmBuffer.copyOfRange(0, pcmSize)
            clearBufferLocked()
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
        synchronized(lock) { clearBufferLocked() }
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
