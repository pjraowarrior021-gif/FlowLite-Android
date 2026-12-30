package com.flowlite.app

import android.text.InputType
import com.flowlite.app.data.LatencyLogEntry
import com.flowlite.app.service.FieldTargetSnapshot
import com.flowlite.app.service.SensitiveFieldDetector
import com.flowlite.app.service.StopCommitCoordinator
import com.flowlite.app.speech.AudioChunker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests reproducing and verifying FlowLite v3.2 reliability fixes (items 1, 2, 5, 9, 10).
 */
class ReliabilityV32Test {

    // === ITEM 1: FieldTargetSnapshot & shared viewId chat-switch detection ===

    @Test
    fun targetSnapshotMatchesIdenticalFieldAndChat() {
        val sig = FieldTargetSnapshot.computeScreenSignature(listOf("Alice", "online"))
        val a = FieldTargetSnapshot("com.whatsapp", 12, "com.whatsapp:id/entry", sig)
        val b = FieldTargetSnapshot("com.whatsapp", 12, "com.whatsapp:id/entry", sig)
        assertTrue(a.matches(b))
    }

    @Test
    fun targetSnapshotRejectsDifferentAppWindowOrViewId() {
        val sig = FieldTargetSnapshot.computeScreenSignature(listOf("Alice"))
        val base = FieldTargetSnapshot("com.whatsapp", 12, "com.whatsapp:id/entry", sig)
        assertFalse(base.matches(base.copy(packageName = "com.google.android.gm")))
        assertFalse(base.matches(base.copy(windowId = 99)))
        assertFalse(base.matches(base.copy(viewId = "com.whatsapp:id/search_src_text")))
        assertFalse(base.matches(null))
    }

    @Test
    fun targetSnapshotDetectsSwitchingChatsSharingSameViewId() {
        val aliceSig = FieldTargetSnapshot.computeScreenSignature(listOf("Alice", "typing…"))
        val bobSig = FieldTargetSnapshot.computeScreenSignature(listOf("Bob", "last seen today"))
        val aliceChat = FieldTargetSnapshot("com.whatsapp", 12, "com.whatsapp:id/entry", aliceSig)
        val bobChat = FieldTargetSnapshot("com.whatsapp", 12, "com.whatsapp:id/entry", bobSig)
        assertFalse(aliceChat.matches(bobChat))
    }

    // === ITEM 2: StopCommitCoordinator (wait for onResults / onError / 2s timeout) ===

    @Test
    fun stopCommitWaitsForFinalOnResultsInsteadOfDestroyingImmediately() {
        val c = StopCommitCoordinator(2000L)
        c.onStart()
        c.onPartial("hello wor")
        assertTrue(c.requestStop())
        assertEquals(StopCommitCoordinator.State.WAITING_FINAL, c.state)

        // Late onResults() arrives before 2 s timeout
        val committed = c.onFinalSegment("hello world from android")
        assertEquals("hello world from android", committed)
        assertEquals(StopCommitCoordinator.State.IDLE, c.state)

        // Subsequent timeout/error must NOT double-commit
        assertNull(c.onStopTimeout())
        assertNull(c.onErrorWhileWaiting())
    }

    @Test
    fun stopCommitFallsBackToLatestPartialOnError() {
        val c = StopCommitCoordinator(2000L)
        c.onStart()
        c.onPartial("meet me at five")
        assertTrue(c.requestStop())
        assertEquals("meet me at five", c.onErrorWhileWaiting())
        assertEquals(StopCommitCoordinator.State.IDLE, c.state)
    }

    @Test
    fun stopCommitFallsBackToLatestPartialOnTimeout() {
        val c = StopCommitCoordinator(2000L)
        c.onStart()
        assertNull(c.onFinalSegment("First sentence."))
        c.onPartial("Second sentence")
        assertTrue(c.requestStop())
        assertEquals("First sentence. Second sentence", c.onStopTimeout())
    }

    @Test
    fun stopCommitCancelDropsEverything() {
        val c = StopCommitCoordinator(2000L)
        c.onStart()
        c.onPartial("secret draft")
        assertTrue(c.requestStop())
        c.cancel()
        assertEquals(StopCommitCoordinator.State.IDLE, c.state)
        assertNull(c.onStopTimeout())
        assertNull(c.onFinalSegment("late text"))
    }

    // === ITEM 5: AudioChunker overlap deduplication ===

    @Test
    fun chunkerDedupesMultiWordHardSplitOverlap() {
        val prev = "we need to ship the release by friday"
        val next = "by Friday morning so everyone can test it"
        assertEquals(
            "we need to ship the release by Friday morning so everyone can test it".replace("Friday", "friday"),
            AudioChunker.dedupeOverlap(prev, next)
        )
    }

    @Test
    fun chunkerDedupesWithPunctuationMismatch() {
        val prev = "please send the report, tomorrow."
        val next = "tomorrow morning before ten"
        assertEquals(
            "please send the report, tomorrow. morning before ten",
            AudioChunker.dedupeOverlap(prev, next)
        )
    }

    @Test
    fun chunkerPreservesNonOverlappingWords() {
        val prev = "first sentence ends here"
        val next = "second sentence begins now"
        assertEquals(
            "first sentence ends here second sentence begins now",
            AudioChunker.dedupeOverlap(prev, next)
        )
    }

    @Test
    fun chunkerDedupesKannadaOverlap() {
        val chunks = listOf("ನಾನು ನಾಳೆ ಬೆಳಿಗ್ಗೆ ಬರುತ್ತೇನೆ", "ಬೆಳಿಗ್ಗೆ ಬರುತ್ತೇನೆ ಮತ್ತು ಕರೆ ಮಾಡುತ್ತೇನೆ")
        assertEquals(
            "ನಾನು ನಾಳೆ ಬೆಳಿಗ್ಗೆ ಬರುತ್ತೇನೆ ಮತ್ತು ಕರೆ ಮಾಡುತ್ತೇನೆ",
            AudioChunker.joinChunks(chunks)
        )
    }

    // === ITEM 9: SensitiveFieldDetector (OTP, PIN, CVV, card via hint/viewId) ===

    @Test
    fun sensitiveFieldDetectorBlocksOtpPinCvvAndCardHintsAndIds() {
        val plainNum = InputType.TYPE_CLASS_NUMBER
        val plainText = InputType.TYPE_CLASS_TEXT

        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, hintText = "Enter 6-digit OTP"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, viewIdResourceName = "com.bank:id/et_upi_pin"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, viewIdResourceName = "com.app:id/mpinInput"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, hintText = "CVV"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, viewIdResourceName = "com.pay:id/cardNumberInput"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainText, contentDescription = "One-time verification code"))
        assertTrue(SensitiveFieldDetector.isSensitive(false, plainNum, hintText = "Enter PIN"))
        assertTrue(SensitiveFieldDetector.isSensitive(true, plainText))
    }

    @Test
    fun sensitiveFieldDetectorDoesNotFalseBlockBenignFields() {
        val plainText = InputType.TYPE_CLASS_TEXT
        assertFalse(SensitiveFieldDetector.isSensitive(false, plainText, hintText = "Share your opinion"))
        assertFalse(SensitiveFieldDetector.isSensitive(false, plainText, hintText = "Spine injury notes"))
        assertFalse(SensitiveFieldDetector.isSensitive(false, plainText, hintText = "Pin a note to top"))
        assertFalse(SensitiveFieldDetector.isSensitive(false, plainText, viewIdResourceName = "com.notes:id/shopping_list"))
        assertFalse(SensitiveFieldDetector.isSensitive(false, plainText, hintText = "Write a birthday card message"))
    }

    // === ITEM 10: LatencyLog contains strictly no transcript keys ===

    @Test
    fun latencyLogSerializesOnlyMetadataNoTranscript() {
        val entry = LatencyLogEntry(
            timestampMs = 1700000000000L,
            engine = "WHISPER_OFFLINE",
            modelId = "whisper-base-int8",
            threads = 4,
            audioDurationMs = 9500L,
            partialWaitMs = 0L,
            stopToInsertMs = 1120L,
            insertMethod = "INSERTED_IME"
        )
        val json = entry.toJsonString()
        assertFalse(json.contains("rawText"))
        assertFalse(json.contains("cleanedText"))
        assertFalse(json.contains("transcript"))
        val parsed = LatencyLogEntry.parse(LatencyLogEntry.serialize(listOf(entry)))
        assertEquals(1, parsed.size)
        assertEquals(4, parsed[0].threads)
        assertEquals(1120L, parsed[0].stopToInsertMs)
        assertNotNull(parsed[0].modelId)
    }
}
