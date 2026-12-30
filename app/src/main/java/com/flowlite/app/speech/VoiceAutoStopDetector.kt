package com.flowlite.app.speech

/**
 * Lightweight, zero-AI RMS energy detector that mimics Wispr Flow's auto-stop-on-pause behavior:
 * - Waits until real speech is detected (>= 2 consecutive frames above speech threshold)
 *   so tapping the bubble in a quiet room never stops prematurely.
 * - Once speech has started, resets the silence counter whenever speech resumes.
 * - Returns true from onFrame() once continuous silence reaches pauseTimeoutMs (1–2 s default).
 */
class VoiceAutoStopDetector(
    private val pauseTimeoutMs: Long = 1600L,
    private val quietMode: Boolean = false
) {
    private val speechThresholdRms: Float = if (quietMode) 0.014f else 0.024f
    private val silenceThresholdRms: Float = if (quietMode) 0.010f else 0.016f

    private var consecutiveSpeechFrames = 0
    private var speechDetected = false
    private var silenceElapsedMs = 0L
    private var triggered = false

    fun reset() {
        consecutiveSpeechFrames = 0
        speechDetected = false
        silenceElapsedMs = 0L
        triggered = false
    }

    /**
     * @return true exactly once when auto-stop should fire.
     */
    fun onFrame(rms: Float, frameDurationMs: Long): Boolean {
        if (triggered) return false

        if (rms >= speechThresholdRms) {
            consecutiveSpeechFrames++
            if (consecutiveSpeechFrames >= 2) {
                speechDetected = true
            }
            silenceElapsedMs = 0L
            return false
        }

        consecutiveSpeechFrames = 0
        if (!speechDetected) return false

        if (rms <= silenceThresholdRms) {
            silenceElapsedMs += frameDurationMs.coerceAtLeast(1L)
            if (silenceElapsedMs >= pauseTimeoutMs) {
                triggered = true
                return true
            }
        }
        return false
    }
}
