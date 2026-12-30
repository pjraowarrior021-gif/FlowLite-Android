package com.flowlite.app.speech

import kotlin.math.sqrt

/**
 * Pure Kotlin silence-based audio chunker so recordings longer than Whisper's 30-second
 * encoder context window never lose words.
 *
 * Strategy:
 * - If audio <= maxChunkSamples (28 s), return a single chunk unchanged.
 * - Otherwise, scan backwards from targetChunkSamples (25 s) down to minChunkSamples (10 s)
 *   for a quiet window (>= 250 ms below silenceRmsThreshold).
 * - If no pause exists, hard-split at maxChunkSamples with a 0.5 s overlap so boundary words
 *   are preserved.
 */
object AudioChunker {

    const val DEFAULT_SAMPLE_RATE = 16_000
    const val DEFAULT_MAX_CHUNK_SEC = 28
    const val DEFAULT_TARGET_CHUNK_SEC = 25
    const val DEFAULT_MIN_CHUNK_SEC = 10
    const val DEFAULT_SILENCE_WINDOW_MS = 250
    const val DEFAULT_SILENCE_RMS = 0.015f
    const val DEFAULT_OVERLAP_MS = 500

    fun chunk(
        samples: FloatArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        maxChunkSec: Int = DEFAULT_MAX_CHUNK_SEC,
        targetChunkSec: Int = DEFAULT_TARGET_CHUNK_SEC,
        minChunkSec: Int = DEFAULT_MIN_CHUNK_SEC,
        silenceWindowMs: Int = DEFAULT_SILENCE_WINDOW_MS,
        silenceRmsThreshold: Float = DEFAULT_SILENCE_RMS,
        overlapMs: Int = DEFAULT_OVERLAP_MS
    ): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        val maxSamples = maxChunkSec * sampleRate
        if (samples.size <= maxSamples) return listOf(samples)

        val targetSamples = targetChunkSec * sampleRate
        val minSamples = minChunkSec * sampleRate
        val windowSamples = (silenceWindowMs * sampleRate) / 1000
        val overlapSamples = (overlapMs * sampleRate) / 1000
        val step = (windowSamples / 2).coerceAtLeast(160)

        val chunks = mutableListOf<FloatArray>()
        var start = 0
        while (start < samples.size) {
            val remaining = samples.size - start
            if (remaining <= maxSamples) {
                chunks.add(samples.copyOfRange(start, samples.size))
                break
            }

            val searchEnd = (start + targetSamples).coerceAtMost(samples.size - windowSamples)
            val searchStart = (start + minSamples).coerceAtMost(searchEnd)

            var splitAt = -1
            var pos = searchEnd
            while (pos >= searchStart) {
                if (windowRms(samples, pos, windowSamples) <= silenceRmsThreshold) {
                    splitAt = pos + (windowSamples / 2)
                    break
                }
                pos -= step
            }

            if (splitAt > start) {
                chunks.add(samples.copyOfRange(start, splitAt))
                start = splitAt
            } else {
                val hardEnd = (start + maxSamples).coerceAtMost(samples.size)
                chunks.add(samples.copyOfRange(start, hardEnd))
                start = (hardEnd - overlapSamples).coerceAtLeast(start + 1)
            }
        }
        return chunks
    }

    private fun windowRms(samples: FloatArray, offset: Int, length: Int): Float {
        val end = (offset + length).coerceAtMost(samples.size)
        val count = (end - offset).coerceAtLeast(1)
        var sumSq = 0.0
        for (i in offset until end) {
            val v = samples[i]
            sumSq += v * v
        }
        return sqrt(sumSq / count).toFloat()
    }
}
