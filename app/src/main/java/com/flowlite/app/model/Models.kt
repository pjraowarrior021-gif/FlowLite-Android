package com.flowlite.app.model

enum class EngineId(val displayName: String, val shortLabel: String) {
    WHISPER_OFFLINE("Whisper Offline (sherpa-onnx)", "Whisper"),
    ANDROID_SPEECH("Android SpeechRecognizer", "Android"),
    CLOUD_OPENAI("Cloud (OpenAI-compatible)", "Cloud")
}

enum class BubbleVisibilityMode(val displayName: String) {
    INPUT_FOCUSED("When input field focused"),
    KEYBOARD_OPEN("Only with keyboard open"),
    ALWAYS("Always show")
}

enum class StyleProfile(val displayName: String, val description: String) {
    BALANCED("Balanced", "Clean punctuation, normal capitalization, natural flow"),
    CASUAL("Casual", "Relaxed chat style; drops trailing period on short messages"),
    PROFESSIONAL("Professional", "Formal contractions expanded, strict capitalization & punctuation"),
    DEVELOPER("Developer", "Preserves code casing, technical jargon & spoken snake/camel/kebab case")
}

enum class RetentionPolicy(val displayName: String) {
    KEEP("Keep history"),
    AUTO_DELETE_24H("Auto-delete after 24h"),
    OFF("Never save history")
}

enum class CommandAction(val displayName: String) {
    CLEAN_FILLERS("Clean fillers"),
    BULLET_LIST("Bullet list"),
    NUMBERED_LIST("Numbered list"),
    FORMAL_TONE("Formal tone"),
    CASUAL_TONE("Casual tone"),
    TITLE_CASE("Title Case"),
    UPPERCASE("UPPERCASE"),
    LOWERCASE("lowercase"),
    SORT_LINES("Sort lines"),
    DEDUPE_LINES("Dedupe lines"),
    WORD_COUNT("Word count")
}

data class DictionaryEntry(
    val spoken: String,
    val replacement: String,
    val caseSensitive: Boolean = false
)

data class VoiceSnippet(
    val trigger: String,
    val expansion: String
)

data class HistoryItem(
    val id: Long,
    val timestampMs: Long,
    val rawText: String,
    val cleanedText: String,
    val appPackage: String,
    val styleProfile: StyleProfile,
    val engineUsed: EngineId = EngineId.ANDROID_SPEECH,
    val fillersRemoved: Int,
    val correctionsApplied: Int,
    val durationMs: Long,
    val stopToInsertMs: Long = 0L
)

data class FlowStats(
    val totalWords: Long = 0L,
    val totalFillersRemoved: Long = 0L,
    val totalCorrections: Long = 0L,
    val totalSessions: Long = 0L,
    val totalDurationMs: Long = 0L,
    val lastLatencyMs: Long = 0L
) {
    /** Estimated minutes saved compared to 40 WPM mobile typing. */
    val estimatedMinutesSaved: Double
        get() = (totalWords / 40.0) - (totalDurationMs / 60000.0)

    val averageWpm: Int
        get() = if (totalDurationMs > 2000L) {
            ((totalWords * 60000.0) / totalDurationMs).toInt().coerceIn(0, 400)
        } else 0
}

data class FlowSettings(
    val languageTag: String = "en-IN", // en-IN (English) or kn-IN (Kannada)
    val preferredEngine: EngineId = EngineId.WHISPER_OFFLINE,
    val modelForEnglish: String = "whisper-base-int8",
    val modelForKannada: String = "whisper-small-int8",
    val strictOffline: Boolean = false,
    val cloudTranscriptionEnabled: Boolean = false,
    val cloudCleanupEnabled: Boolean = false,
    val cloudBaseUrl: String = "https://api.openai.com/v1",
    val cloudTranscriptionModel: String = "whisper-1",
    val cloudCleanupModel: String = "gpt-4o-mini",
    val bubbleVisibilityMode: BubbleVisibilityMode = BubbleVisibilityMode.INPUT_FOCUSED,
    val preferOffline: Boolean = true,
    val enableLivePartials: Boolean = false,
    val whisperThreads: Int = 4,
    val holdToTalkEnabled: Boolean = false,
    val autoStopOnPause: Boolean = true,
    val pauseTimeoutMs: Long = 1600L,
    val whisperQuietMode: Boolean = false,
    val removeFillers: Boolean = true,
    val removeHinglishFillers: Boolean = false,
    val removeStutters: Boolean = true,
    val enableBacktrackCorrections: Boolean = true,
    val enableSmartPunctuation: Boolean = true,
    val enableNumberFormatting: Boolean = true,
    val enableListFormatting: Boolean = true,
    val enableDeveloperSyntax: Boolean = true,
    val enableSnippets: Boolean = true,
    val enableDictionary: Boolean = true,
    val hideInBankingApps: Boolean = true,
    val bubbleSizeDp: Int = 56,
    val bubbleOpacityPercent: Int = 94,
    val bubbleAutoShrink: Boolean = true,
    val maxSessionSeconds: Int = 300,
    val defaultStyle: StyleProfile = StyleProfile.BALANCED,
    val retentionPolicy: RetentionPolicy = RetentionPolicy.KEEP
)

data class ProcessingResult(
    val rawText: String,
    val cleanedText: String,
    val fillersRemoved: Int,
    val correctionsApplied: Int,
    val appliedStyle: StyleProfile,
    val stagesApplied: List<String>
)
