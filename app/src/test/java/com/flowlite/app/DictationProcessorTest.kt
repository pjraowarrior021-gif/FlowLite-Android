package com.flowlite.app

import com.flowlite.app.engine.CommandTransformer
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.engine.NumberFormatter
import com.flowlite.app.engine.StyleProfiles
import com.flowlite.app.model.CommandAction
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.model.StyleProfile
import com.flowlite.app.security.NetworkGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationProcessorTest {

    private val processor = DictationProcessor()

    // --- Core v2 tests (12) ---

    @Test
    fun removesFillersAndStutters() {
        val res = processor.process("um I I want to uh go to the the store you know")
        assertEquals("I want to go to the store.", res.cleanedText)
        assertTrue(res.fillersRemoved >= 4)
    }

    @Test
    fun handlesSelfCorrectionTime() {
        val res = processor.process("let's meet at 5 pm no actually 6 pm")
        assertEquals("Let's meet at 6 pm.", res.cleanedText)
        assertEquals(1, res.correctionsApplied)
    }

    @Test
    fun handlesSelfCorrectionDay() {
        val res = processor.process("send the report monday wait sorry tuesday")
        assertEquals("Send the report tuesday.", res.cleanedText)
        assertEquals(1, res.correctionsApplied)
    }

    @Test
    fun handlesScratchThat() {
        val res = processor.process("hello world. forget this bad line scratch that")
        assertEquals("Hello world.", res.cleanedText)
        assertEquals(1, res.correctionsApplied)
    }

    @Test
    fun formatsSpokenPunctuationAndQuestions() {
        val res = processor.process("what time is the call tomorrow")
        assertEquals("What time is the call tomorrow?", res.cleanedText)

        val res2 = processor.process("hello comma world exclamation mark")
        assertEquals("Hello, world!", res2.cleanedText)
    }

    @Test
    fun formatsNumberedLists() {
        val res = processor.process("buy 1. apples 2. bananas 3. oranges")
        assertTrue(res.cleanedText.contains("1. Apples"))
        assertTrue(res.cleanedText.contains("2. Bananas"))
        assertTrue(res.cleanedText.contains("3. Oranges"))
    }

    @Test
    fun formatsDeveloperSyntaxAndEmail() {
        val res = processor.process(
            "email john dot doe at gmail dot com about camel case user profile id and snake case max retry count",
            styleOverride = StyleProfile.DEVELOPER
        )
        assertTrue("Expected john.doe@gmail.com in: ${res.cleanedText}", res.cleanedText.contains("john.doe@gmail.com"))
        assertTrue("Expected userProfileId in: ${res.cleanedText}", res.cleanedText.contains("userProfileId"))
        assertTrue("Expected max_retry_count in: ${res.cleanedText}", res.cleanedText.contains("max_retry_count"))
    }

    @Test
    fun appliesDictionaryAndSnippets() {
        val res = processor.process("deploy on super base and send my email")
        assertTrue("Expected Supabase in: ${res.cleanedText}", res.cleanedText.contains("Supabase"))
        assertTrue("Expected you@example.com in: ${res.cleanedText}", res.cleanedText.contains("you@example.com"))
    }

    @Test
    fun appliesHinglishFillerRemoval() {
        val res = processor.process("matlab kal meeting hai yaar", FlowSettings(removeHinglishFillers = true))
        assertEquals("Kal meeting hai.", res.cleanedText)
    }

    @Test
    fun casualStyleDropsShortPeriod() {
        val res = processor.process("on my way home", styleOverride = StyleProfile.CASUAL)
        assertEquals("On my way home", res.cleanedText)
    }

    @Test
    fun bankingAppDetectionWorks() {
        assertTrue(StyleProfiles.isBankingOrSensitiveApp("com.phonepe.app"))
        assertTrue(StyleProfiles.isBankingOrSensitiveApp("com.google.android.apps.nbu.paisa.user"))
        assertTrue(StyleProfiles.isBankingOrSensitiveApp("com.example.netbanking"))
        assertFalse(StyleProfiles.isBankingOrSensitiveApp("com.whatsapp"))
    }

    @Test
    fun commandModeTransformsWork() {
        assertEquals("• apples\n• bananas", CommandTransformer.apply("apples, bananas", CommandAction.BULLET_LIST))
        assertEquals("Going to send it as soon as possible.", CommandTransformer.apply("gonna send it asap", CommandAction.FORMAL_TONE))
        assertEquals("HELLO", CommandTransformer.apply("hello", CommandAction.UPPERCASE))
        assertEquals(
            "a\nb\nc",
            CommandTransformer.apply("c\na\nb\na", CommandAction.DEDUPE_LINES).let {
                CommandTransformer.apply(it, CommandAction.SORT_LINES)
            }
        )
    }

    // --- Strict Offline NetworkGuard test ---

    @Test(expected = NetworkGuard.StrictOfflineException::class)
    fun strictOfflineBlocksNetworkCalls() {
        NetworkGuard.requireOnline(FlowSettings(strictOffline = true))
    }

    // --- 35 MUST-NOT-CHANGE sentences ---

    @Test
    fun mustNotChangeSentencesStayIntact() {
        val mustNotChange = listOf(
            "The trial period ends Friday.",
            "Delete that file.",
            "Never mind the cost.",
            "She had had enough.",
            "When I get home I'll call.",
            "The grace period lasts ten days.",
            "Forget that idea for now.",
            "Cancel that meeting tomorrow.",
            "Remove that row from the sheet.",
            "He actually liked the presentation.",
            "It actually works offline.",
            "We need a short period of rest.",
            "The waiting period is over.",
            "That notice period is two weeks.",
            "The billing period closes tonight.",
            "When we arrive we will check in.",
            "What I meant was simple.",
            "How I learned Kotlin took practice.",
            "Where I live it rains often.",
            "When she calls I will answer.",
            "When he finishes we can leave.",
            "When they agree we will start.",
            "When it stops raining let us walk.",
            "I know that that is true.",
            "She is very very happy today.",
            "Please check the probation period terms.",
            "The cooling period ends next week.",
            "This time period covers October.",
            "I actually agree with your plan.",
            "He said goodbye far far away.",
            "Send the confirmation before Monday.",
            "Please keep the backup folder safe.",
            "We reviewed every single detail.",
            "The team shipped the release cleanly.",
            "Our server runs smoothly tonight."
        )
        for (sentence in mustNotChange) {
            val out = processor.process(sentence).cleanedText
            assertEquals("Must-not-change failed for: $sentence", sentence, out)
        }
    }

    // --- 30 Cleanup / Filler / Backtrack / Stutter sentences ---

    @Test
    fun cleansFillersBacktracksAndStuttersBatch() {
        val cases = listOf(
            "um hello world" to "Hello world.",
            "uh thanks for calling" to "Thanks for calling.",
            "hmm I need more coffee" to "I need more coffee.",
            "you know we should leave now" to "We should leave now.",
            "I mean the design looks great" to "The design looks great.",
            "it is basically ready" to "It is ready.",
            "it was literally raining" to "It was raining.",
            "I I am coming now" to "I am coming now.",
            "we we finished early" to "We finished early.",
            "the the link broke" to "The link broke.",
            "go to to the office" to "Go to the office.",
            "dont forget the keys" to "Don't forget the keys.",
            "i cant make it today" to "I can't make it today.",
            "we wont delay this" to "We won't delay this.",
            "he didnt reply yet" to "He didn't reply yet.",
            "it isnt finished" to "It isn't finished.",
            "they arent ready" to "They aren't ready.",
            "she wasnt there" to "She wasn't there.",
            "we werent invited" to "We weren't invited.",
            "that doesnt matter" to "That doesn't matter.",
            "you shouldnt worry" to "You shouldn't worry.",
            "he wouldnt listen" to "He wouldn't listen.",
            "i couldnt attend" to "I couldn't attend.",
            "call me at 2 pm wait no 3 pm" to "Call me at 3 pm.",
            "ship it wednesday wait sorry thursday" to "Ship it thursday.",
            "pick red or rather blue" to "Pick blue.",
            "book 4 pm no actually 5 pm" to "Book 5 pm.",
            "draft sent. wrong note scratch that" to "Draft sent.",
            "never mind." to "",
            "ah yes I understand" to "Yes I understand."
        )
        for ((input, expected) in cases) {
            val out = processor.process(input).cleanedText
            assertEquals("Cleanup failed for: $input", expected, out)
        }
    }

    // --- 20 Number Formatting sentences (years, times, phone numbers, decimals) ---

    @Test
    fun formatsNumbersAsDigitsBatch() {
        val cases = listOf(
            "the year is twenty twenty six" to "the year is 2026",
            "founded in nineteen ninety nine" to "founded in 1999",
            "updated in two thousand twenty four" to "updated in 2024",
            "released in two thousand and ten" to "released in 2010",
            "graduated in twenty nineteen" to "graduated in 2019",
            "born in nineteen eighty five" to "born in 1985",
            "archived in nineteen seventy two" to "archived in 1972",
            "started in nineteen fourteen" to "started in 1914",
            "plan for twenty thirty" to "plan for 2030",
            "pi is three point one four" to "pi is 3.14",
            "version two point five" to "version 2.5",
            "ratio zero point seven five" to "ratio 0.75",
            "rating four point eight" to "rating 4.8",
            "score nine point two five" to "score 9.25",
            "meet at three thirty pm" to "meet at 3:30 pm",
            "alarm at six fifteen am" to "alarm at 6:15 am",
            "call at ten forty five pm" to "call at 10:45 pm",
            "dinner at eight o'clock" to "dinner at 8:00",
            "call nine eight seven six five four three two one zero" to "call 9876543210",
            "dial nine one two three four five six seven" to "dial 91234567"
        )
        for ((input, expected) in cases) {
            val out = NumberFormatter.format(input)
            assertEquals("Number format failed for: $input", expected, out)
        }
    }

    // --- 20 Spoken Punctuation, Lists, Kannada Unicode & Style sentences ---

    @Test
    fun spokenPunctuationListsAndKannadaSafety() {
        val cases = listOf(
            "are you coming today" to "Are you coming today?",
            "where is the station" to "Where is the station?",
            "who wrote this code" to "Who wrote this code?",
            "how does it work" to "How does it work?",
            "why did it fail" to "Why did it fail?",
            "can you review this" to "Can you review this?",
            "could you send the link" to "Could you send the link?",
            "would you join tomorrow" to "Would you join tomorrow?",
            "should we deploy now" to "Should we deploy now?",
            "is it ready yet" to "Is it ready yet?",
            "yes comma definitely period" to "Yes, definitely.",
            "wait exclamation mark" to "Wait!",
            "hello full stop" to "Hello.",
            "note colon check logs" to "Note: check logs.",
            "a semicolon b" to "A; b.",
            "open quote hi close quote" to "\"Hi\".",
            "use open paren v3 close paren" to "Use (v3).",
            "ನಮಸ್ಕಾರ ಹೇಗಿದ್ದೀರಾ" to "ನಮಸ್ಕಾರ ಹೇಗಿದ್ದೀರಾ",
            "ಇಂದು ಮೀಟಿಂಗ್ ಇದೆ" to "ಇಂದು ಮೀಟಿಂಗ್ ಇದೆ",
            "ಬೆಂಗಳೂರು ಹವಾಮಾನ ಚೆನ್ನಾಗಿದೆ" to "ಬೆಂಗಳೂರು ಹವಾಮಾನ ಚೆನ್ನಾಗಿದೆ"
        )
        for ((input, expected) in cases) {
            val out = processor.process(input).cleanedText
            assertEquals("Case failed for: $input", expected, out)
        }
    }

    // --- v3.1 Number Must-Not-Change tests ---

    @Test
    fun numbersMustNotChangeIdioms() {
        val cases = listOf(
            "One of them.",
            "Twenty twenty vision.",
            "Twenty twenty hindsight.",
            "Two of us went home.",
            "Three years ago."
        )
        for (sentence in cases) {
            val out = processor.process(sentence).cleanedText
            assertEquals("Number must-not-change failed for: $sentence", sentence, out)
        }
    }

    // --- v3.1 Kannada & Mixed Kannada-English passthrough ---

    @Test
    fun kannadaMixedPreservesEnglishRulesSkipped() {
        val mixed = "um ಇಂದು meeting at three thirty pm no actually 4 pm"
        val res = processor.process(mixed, FlowSettings(languageTag = "kn-IN"))
        // English filler, backtrack, and number rules must NOT alter mixed Kannada-English text
        assertEquals(mixed, res.cleanedText)
        assertTrue(res.stagesApplied.contains("kannada-passthrough"))
    }

    // --- v3.1 AudioChunker 60s silence-based splitting ---

    @Test
    fun audioChunkerSplits60SecondRecordingAtSilenceWithoutDroppingAudio() {
        val sr = 16_000
        val total = FloatArray(sr * 60) { 0.2f } // loud speech
        // Add quiet pauses at 20s and 42s (0.4s each)
        for (i in (sr * 20) until (sr * 20 + sr * 4 / 10)) total[i] = 0.001f
        for (i in (sr * 42) until (sr * 42 + sr * 4 / 10)) total[i] = 0.001f

        val chunks = com.flowlite.app.speech.AudioChunker.chunk(total, sampleRate = sr)
        assertTrue("Expected >= 3 chunks for 60s audio, got ${chunks.size}", chunks.size >= 3)
        assertTrue("All chunks must be <= 28s", chunks.all { it.size <= sr * 28 })
        assertEquals("Silence-split chunks must preserve exact sample count", total.size, chunks.sumOf { it.size })
    }

    @Test
    fun audioChunkerHardSplitsContinuous60SecondAudioWithOverlap() {
        val sr = 16_000
        val total = FloatArray(sr * 60) { 0.25f } // no pauses at all
        val chunks = com.flowlite.app.speech.AudioChunker.chunk(total, sampleRate = sr)
        assertTrue("Expected >= 3 chunks for continuous 60s audio, got ${chunks.size}", chunks.size >= 3)
        assertTrue("All chunks must be <= 28s", chunks.all { it.size <= sr * 28 })
        assertTrue("Overlapped total samples should be >= original", chunks.sumOf { it.size } >= total.size)
    }

    // --- Auto-stop on pause (Wispr Flow style) tests ---

    @Test
    fun autoStopDoesNotTriggerBeforeSpeechStarts() {
        val detector = com.flowlite.app.speech.VoiceAutoStopDetector(pauseTimeoutMs = 1600L)
        repeat(50) { // 5 seconds of silence before talking
            assertFalse(detector.onFrame(0.002f, 100L))
        }
    }

    @Test
    fun autoStopTriggersAfterPauseFollowingSpeech() {
        val detector = com.flowlite.app.speech.VoiceAutoStopDetector(pauseTimeoutMs = 1600L)
        // User speaks for 1 second
        repeat(10) { assertFalse(detector.onFrame(0.08f, 100L)) }
        // User pauses for 1.5 seconds (not yet)
        repeat(15) { assertFalse(detector.onFrame(0.004f, 100L)) }
        // 16th frame hits 1.6 seconds -> triggers!
        assertTrue(detector.onFrame(0.004f, 100L))
        // Subsequent frames do not re-trigger
        assertFalse(detector.onFrame(0.004f, 100L))
    }

    @Test
    fun autoStopResetsSilenceTimerWhenSpeechResumes() {
        val detector = com.flowlite.app.speech.VoiceAutoStopDetector(pauseTimeoutMs = 1600L)
        repeat(5) { assertFalse(detector.onFrame(0.08f, 100L)) }
        // Brief 1.0s thinking pause
        repeat(10) { assertFalse(detector.onFrame(0.003f, 100L)) }
        // Resumes speaking -> resets counter
        assertFalse(detector.onFrame(0.07f, 100L))
        // Another 1.0s pause must NOT trigger
        repeat(10) { assertFalse(detector.onFrame(0.003f, 100L)) }
    }

    @Test
    fun autoStopQuietModeDetectsSoftSpeech() {
        val detector = com.flowlite.app.speech.VoiceAutoStopDetector(pauseTimeoutMs = 1500L, quietMode = true)
        // Soft whispered speech (0.018 RMS — below normal threshold 0.024, above quiet threshold 0.014)
        repeat(5) { assertFalse(detector.onFrame(0.018f, 100L)) }
        repeat(14) { assertFalse(detector.onFrame(0.003f, 100L)) }
        assertTrue(detector.onFrame(0.003f, 100L))
    }

    @Test
    fun backtrackDropsSpokenMultiWordTime() {
        val result = processor.process("um meet at three thirty pm no actually 4 pm comma twenty twenty six")
        assertEquals("Meet at 4 pm, 2026.", result.cleanedText)
    }
}
