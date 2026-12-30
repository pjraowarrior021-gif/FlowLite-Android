package com.flowlite.app

import com.flowlite.app.data.LatencyLogEntry
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.model.StyleProfile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Golden TDD suite for FlowLite's deterministic cleanup pipeline,
 * anti-overcleaning guards, and rolling-median warm latency telemetry.
 */
class GoldenCleanupAndLatencyTest {

    private val processor = DictationProcessor()

    private fun run(input: String, profile: StyleProfile): String =
        processor.process(
            rawText = input,
            settings = FlowSettings(defaultStyle = profile),
            dictionary = processor.defaultDictionary(),
            snippets = processor.defaultSnippets(),
            styleOverride = profile
        ).cleanedText

    @Test
    fun golden01_coreBacktrackFillerPunctYear() {
        assertEquals(
            "Meet at 4 pm, 2026.",
            run("um meet at three thirty pm no actually 4 pm comma twenty twenty six", StyleProfile.PROFESSIONAL)
        )
    }

    @Test
    fun golden02_falseBacktrackGuardReportingVerb() {
        assertEquals(
            "I told him no, actually I think the old API works better than the new one.",
            run("I told him no actually I think the old API works better than the new one", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden03_fillerLikeVsVerbLike() {
        assertEquals(
            "We have three servers and I like the third one best.",
            run("we have like three servers and I like the third one best", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden04_clauseScopedBacktrackAndVocativeComma() {
        assertEquals(
            "Hello, Trisha, did you check the pull request? Check the issue tracker instead.",
            run("hello trisha did you check the pull request or wait no check the issue tracker instead", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden05_vocativeCommaHelloGuys() {
        assertEquals(
            "Hello guys, what are you doing?",
            run("hello guys what are you doing question mark", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden06_digitStringVsCompoundNumber() {
        assertEquals(
            "Send it to port 8080 or 443.",
            run("send it to port eight zero eight zero or four forty three", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden07_developerCasingAndLiteralNo() {
        assertEquals(
            "The variable is called user_id_count and the flag is not no.",
            run("the variable is called user id underscore count and the flag is not no", StyleProfile.DEVELOPER)
        )
    }

    @Test
    fun golden08_quoteSpacingAndProtectedQuoteSpan() {
        assertEquals(
            "She said, \"I don't want to go.\"",
            run("she said comma open quote I don't want to go period close quote", StyleProfile.PROFESSIONAL)
        )
    }

    @Test
    fun golden09_zeroUnnecessaryCleanupNegativeTest() {
        assertEquals(
            "It looks like a clean fix so we should keep it as is.",
            run("it looks like a clean fix so we should keep it as is", StyleProfile.BALANCED)
        )
    }

    @Test
    fun golden10_professionalContractionExpansionOutsideQuotes() {
        assertEquals(
            "I cannot join today because I am testing the new build.",
            run("I can't join today because I'm testing the new build", StyleProfile.PROFESSIONAL)
        )
    }

    // === Latency rolling median & formatting ===

    private fun warmEntry(warmMs: Long, isWarm: Boolean = true) = LatencyLogEntry(
        timestampMs = 1L,
        engine = "WHISPER_OFFLINE",
        modelId = "whisper-base-int8",
        threads = 4,
        audioDurationMs = 5000L,
        partialWaitMs = 0L,
        stopToInsertMs = warmMs,
        insertMethod = "INSERTED_IME",
        prepMs = 20L,
        decodeMs = (warmMs - 10L).coerceAtLeast(0L),
        cleanupMs = 10L,
        warmTotalMs = warmMs,
        isWarm = isWarm
    )

    @Test
    fun latencyRollingMedianExcludesColdStartAndTakesLast10Warm() {
        val entries = listOf(
            warmEntry(1669L, isWarm = false), // cold start MUST be excluded
            warmEntry(400L),
            warmEntry(420L),
            warmEntry(410L),
            warmEntry(500L),
            warmEntry(450L)
        )
        assertEquals(420L, LatencyLogEntry.rollingMedianWarmMs(entries))
    }

    @Test
    fun latencyRollingMedianUsesOnlyMostRecent10WarmRuns() {
        val entries = (1..10).map { warmEntry(300L + it * 10L) } +
            listOf(warmEntry(2500L), warmEntry(2900L)) // older slow runs outside window
        // Last 10 warm: 310..400 -> median of 350 and 360 = 355
        assertEquals(355L, LatencyLogEntry.rollingMedianWarmMs(entries))
    }

    @Test
    fun latencyFormattingMatchesSpec() {
        assertEquals("—", LatencyLogEntry.formatLatency(0L))
        assertEquals("420ms", LatencyLogEntry.formatLatency(420L))
        assertEquals("999ms", LatencyLogEntry.formatLatency(999L))
        assertEquals("1.00s", LatencyLogEntry.formatLatency(1000L))
        assertEquals("1.67s", LatencyLogEntry.formatLatency(1669L))
    }
}
