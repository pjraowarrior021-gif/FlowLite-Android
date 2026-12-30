package com.flowlite.app.service

/**
 * Pure-Kotlin state machine coordinating FlowSpeechController.stopAndCommit() so the
 * recognizer is NOT destroyed before its final onResults() arrives.
 *
 * - On stop(): enters WAITING_FINAL and waits up to 2,000 ms for onResults() or onError().
 * - Keeps latestPartial as a backup if onError() or timeout fires with no final result.
 * - Guarantees commit runs at most once per session and ignores callbacks after cancel().
 */
class StopCommitCoordinator(
    val stopTimeoutMs: Long = DEFAULT_STOP_TIMEOUT_MS
) {
    enum class State { IDLE, LISTENING, WAITING_FINAL }

    var state: State = State.IDLE
        private set

    private val accumulatedSegments = mutableListOf<String>()
    private var latestPartial: String = ""

    fun onStart() {
        state = State.LISTENING
        accumulatedSegments.clear()
        latestPartial = ""
    }

    fun onPartial(text: String) {
        val cleaned = text.trim()
        if (cleaned.isNotEmpty()) {
            latestPartial = cleaned
        }
    }

    /**
     * Records a completed segment from SpeechRecognizer.onResults().
     * Returns the final combined text if we were waiting for stop commit, else null.
     */
    fun onFinalSegment(segment: String): String? {
        val cleaned = segment.trim()
        if (cleaned.isNotEmpty()) {
            accumulatedSegments.add(cleaned)
            latestPartial = ""
        }
        return if (state == State.WAITING_FINAL) {
            finishAndCombine(fallbackPartial = null)
        } else {
            null
        }
    }

    /**
     * Called when user or auto-stop triggers stopAndCommit().
     * Returns true if the caller should invoke recognizer.stopListening() and schedule the timeout.
     */
    fun requestStop(): Boolean {
        if (state != State.LISTENING) return false
        state = State.WAITING_FINAL
        return true
    }

    /**
     * Called when SpeechRecognizer.onError() fires while waiting for final results.
     * Falls back to accumulated segments + latestPartial backup.
     */
    fun onErrorWhileWaiting(): String? {
        if (state != State.WAITING_FINAL) return null
        return finishAndCombine(fallbackPartial = latestPartial)
    }

    /**
     * Called when the 2 s wait timeout expires after stopListening().
     * Falls back to accumulated segments + latestPartial backup.
     */
    fun onStopTimeout(): String? {
        if (state != State.WAITING_FINAL) return null
        return finishAndCombine(fallbackPartial = latestPartial)
    }

    fun cancel() {
        state = State.IDLE
        accumulatedSegments.clear()
        latestPartial = ""
    }

    fun currentPreview(partial: String): String {
        val cleaned = partial.trim()
        return if (cleaned.isEmpty()) accumulatedSegments.joinToString(" ").trim()
        else (accumulatedSegments + cleaned).joinToString(" ").trim()
    }

    private fun finishAndCombine(fallbackPartial: String?): String {
        state = State.IDLE
        val pieces = accumulatedSegments.toMutableList()
        if (!fallbackPartial.isNullOrBlank()) {
            val trimmed = fallbackPartial.trim()
            val alreadyIncluded = pieces.lastOrNull()?.equals(trimmed, ignoreCase = true) == true
            if (!alreadyIncluded) {
                pieces.add(trimmed)
            }
        }
        accumulatedSegments.clear()
        latestPartial = ""
        return pieces.joinToString(" ").trim()
    }

    companion object {
        const val DEFAULT_STOP_TIMEOUT_MS = 2000L
    }
}
