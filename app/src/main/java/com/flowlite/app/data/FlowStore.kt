package com.flowlite.app.data

import android.content.Context
import android.content.SharedPreferences
import com.flowlite.app.engine.DictationProcessor
import com.flowlite.app.model.BubbleVisibilityMode
import com.flowlite.app.model.DictionaryEntry
import com.flowlite.app.model.EngineId
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.model.FlowStats
import com.flowlite.app.model.HistoryItem
import com.flowlite.app.model.RetentionPolicy
import com.flowlite.app.model.StyleProfile
import com.flowlite.app.model.VoiceSnippet
import org.json.JSONArray
import org.json.JSONObject

class FlowStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "flowlite_local_store"
        private const val KEY_SETTINGS = "settings_json"
        private const val KEY_DICT = "dictionary_json"
        private const val KEY_SNIPPETS = "snippets_json"
        private const val KEY_APP_STYLES = "app_styles_json"
        private const val KEY_BLOCKED_APPS = "blocked_apps_json"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_STATS = "stats_json"
        private const val KEY_LAST_TRANSCRIPTION = "last_transcription"
        private const val KEY_UNDO_TEXT = "undo_last_text"
        private const val KEY_UNDO_PKG = "undo_last_pkg"
        private const val KEY_LATENCY_LOG = "latency_log_json"
        private const val MAX_HISTORY_ITEMS = 250
        private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
    }

    fun getSettings(): FlowSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return FlowSettings()
        return runCatching {
            val o = JSONObject(raw)
            FlowSettings(
                languageTag = o.optString("languageTag", "en-IN"),
                preferredEngine = EngineId.entries.find { it.name == o.optString("preferredEngine") }
                    ?: EngineId.WHISPER_OFFLINE,
                modelForEnglish = o.optString("modelForEnglish", "whisper-base-int8"),
                modelForKannada = o.optString("modelForKannada", "whisper-small-int8"),
                strictOffline = o.optBoolean("strictOffline", false),
                cloudTranscriptionEnabled = o.optBoolean("cloudTranscriptionEnabled", false),
                cloudCleanupEnabled = o.optBoolean("cloudCleanupEnabled", false),
                cloudBaseUrl = o.optString("cloudBaseUrl", "https://api.openai.com/v1"),
                cloudTranscriptionModel = o.optString("cloudTranscriptionModel", "whisper-1"),
                cloudCleanupModel = o.optString("cloudCleanupModel", "gpt-4o-mini"),
                bubbleVisibilityMode = BubbleVisibilityMode.entries.find { it.name == o.optString("bubbleVisibilityMode") }
                    ?: BubbleVisibilityMode.INPUT_FOCUSED,
                preferOffline = o.optBoolean("preferOffline", true),
                enableLivePartials = o.optBoolean("enableLivePartials", false),
                whisperThreads = if (o.optInt("whisperThreads", 4) == 2) 2 else 4,
                holdToTalkEnabled = o.optBoolean("holdToTalkEnabled", false),
                autoStopOnPause = o.optBoolean("autoStopOnPause", true),
                pauseTimeoutMs = o.optLong("pauseTimeoutMs", 1600L).coerceIn(1000L, 3500L),
                whisperQuietMode = o.optBoolean("whisperQuietMode", false),
                removeFillers = o.optBoolean("removeFillers", true),
                removeHinglishFillers = o.optBoolean("removeHinglishFillers", false),
                removeStutters = o.optBoolean("removeStutters", true),
                enableBacktrackCorrections = o.optBoolean("enableBacktrackCorrections", true),
                enableSmartPunctuation = o.optBoolean("enableSmartPunctuation", true),
                enableNumberFormatting = o.optBoolean("enableNumberFormatting", true),
                enableListFormatting = o.optBoolean("enableListFormatting", true),
                enableDeveloperSyntax = o.optBoolean("enableDeveloperSyntax", true),
                enableSnippets = o.optBoolean("enableSnippets", true),
                enableDictionary = o.optBoolean("enableDictionary", true),
                hideInBankingApps = o.optBoolean("hideInBankingApps", true),
                bubbleSizeDp = o.optInt("bubbleSizeDp", 56).coerceIn(40, 80),
                bubbleOpacityPercent = o.optInt("bubbleOpacityPercent", 94).coerceIn(40, 100),
                bubbleAutoShrink = o.optBoolean("bubbleAutoShrink", true),
                maxSessionSeconds = o.optInt("maxSessionSeconds", 300).coerceIn(30, 600),
                defaultStyle = StyleProfile.entries.find { it.name == o.optString("defaultStyle") }
                    ?: StyleProfile.BALANCED,
                retentionPolicy = RetentionPolicy.entries.find { it.name == o.optString("retentionPolicy") }
                    ?: RetentionPolicy.KEEP
            )
        }.getOrDefault(FlowSettings())
    }

    fun saveSettings(s: FlowSettings) {
        val o = JSONObject().apply {
            put("languageTag", s.languageTag)
            put("preferredEngine", s.preferredEngine.name)
            put("modelForEnglish", s.modelForEnglish)
            put("modelForKannada", s.modelForKannada)
            put("strictOffline", s.strictOffline)
            put("cloudTranscriptionEnabled", s.cloudTranscriptionEnabled)
            put("cloudCleanupEnabled", s.cloudCleanupEnabled)
            put("cloudBaseUrl", s.cloudBaseUrl)
            put("cloudTranscriptionModel", s.cloudTranscriptionModel)
            put("cloudCleanupModel", s.cloudCleanupModel)
            put("bubbleVisibilityMode", s.bubbleVisibilityMode.name)
            put("preferOffline", s.preferOffline)
            put("enableLivePartials", s.enableLivePartials)
            put("whisperThreads", if (s.whisperThreads == 2) 2 else 4)
            put("holdToTalkEnabled", s.holdToTalkEnabled)
            put("autoStopOnPause", s.autoStopOnPause)
            put("pauseTimeoutMs", s.pauseTimeoutMs)
            put("whisperQuietMode", s.whisperQuietMode)
            put("removeFillers", s.removeFillers)
            put("removeHinglishFillers", s.removeHinglishFillers)
            put("removeStutters", s.removeStutters)
            put("enableBacktrackCorrections", s.enableBacktrackCorrections)
            put("enableSmartPunctuation", s.enableSmartPunctuation)
            put("enableNumberFormatting", s.enableNumberFormatting)
            put("enableListFormatting", s.enableListFormatting)
            put("enableDeveloperSyntax", s.enableDeveloperSyntax)
            put("enableSnippets", s.enableSnippets)
            put("enableDictionary", s.enableDictionary)
            put("hideInBankingApps", s.hideInBankingApps)
            put("bubbleSizeDp", s.bubbleSizeDp)
            put("bubbleOpacityPercent", s.bubbleOpacityPercent)
            put("bubbleAutoShrink", s.bubbleAutoShrink)
            put("maxSessionSeconds", s.maxSessionSeconds)
            put("defaultStyle", s.defaultStyle.name)
            put("retentionPolicy", s.retentionPolicy.name)
        }
        prefs.edit().putString(KEY_SETTINGS, o.toString()).apply()
    }

    fun saveLastTranscription(text: String) {
        prefs.edit().putString(KEY_LAST_TRANSCRIPTION, text).apply()
    }

    fun getLastTranscription(): String = prefs.getString(KEY_LAST_TRANSCRIPTION, "").orEmpty()

    fun saveUndoInsert(insertedText: String, targetPackage: String) {
        prefs.edit()
            .putString(KEY_UNDO_TEXT, insertedText)
            .putString(KEY_UNDO_PKG, targetPackage)
            .apply()
    }

    fun getUndoInsert(): Pair<String, String> =
        prefs.getString(KEY_UNDO_TEXT, "").orEmpty() to prefs.getString(KEY_UNDO_PKG, "").orEmpty()

    fun clearUndoInsert() {
        prefs.edit().remove(KEY_UNDO_TEXT).remove(KEY_UNDO_PKG).apply()
    }

    fun getDictionary(): List<DictionaryEntry> {
        val raw = prefs.getString(KEY_DICT, null) ?: return DictationProcessor().defaultDictionary()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DictionaryEntry(
                    spoken = o.getString("spoken"),
                    replacement = o.getString("replacement"),
                    caseSensitive = o.optBoolean("caseSensitive", false)
                )
            }
        }.getOrElse { DictationProcessor().defaultDictionary() }
    }

    fun saveDictionary(entries: List<DictionaryEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("spoken", e.spoken)
                put("replacement", e.replacement)
                put("caseSensitive", e.caseSensitive)
            })
        }
        prefs.edit().putString(KEY_DICT, arr.toString()).apply()
    }

    fun getSnippets(): List<VoiceSnippet> {
        val raw = prefs.getString(KEY_SNIPPETS, null) ?: return DictationProcessor().defaultSnippets()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                VoiceSnippet(o.getString("trigger"), o.getString("expansion"))
            }
        }.getOrElse { DictationProcessor().defaultSnippets() }
    }

    fun saveSnippets(snippets: List<VoiceSnippet>) {
        val arr = JSONArray()
        for (s in snippets) {
            arr.put(JSONObject().apply {
                put("trigger", s.trigger)
                put("expansion", s.expansion)
            })
        }
        prefs.edit().putString(KEY_SNIPPETS, arr.toString()).apply()
    }

    fun getAppStyleOverrides(): Map<String, StyleProfile> {
        val raw = prefs.getString(KEY_APP_STYLES, null) ?: return emptyMap()
        return runCatching {
            val o = JSONObject(raw)
            val map = mutableMapOf<String, StyleProfile>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                StyleProfile.entries.find { it.name == o.optString(k) }?.let { map[k] = it }
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun saveAppStyleOverrides(map: Map<String, StyleProfile>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v.name) }
        prefs.edit().putString(KEY_APP_STYLES, o.toString()).apply()
    }

    fun getExtraBlockedApps(): Set<String> {
        val raw = prefs.getString(KEY_BLOCKED_APPS, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    fun saveExtraBlockedApps(apps: Set<String>) {
        val arr = JSONArray()
        apps.forEach { arr.put(it) }
        prefs.edit().putString(KEY_BLOCKED_APPS, arr.toString()).apply()
    }

    fun getHistory(): List<HistoryItem> {
        val policy = getSettings().retentionPolicy
        if (policy == RetentionPolicy.OFF) return emptyList()

        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        val list = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HistoryItem(
                    id = o.optLong("id", i.toLong()),
                    timestampMs = o.optLong("timestampMs", 0L),
                    rawText = o.optString("rawText"),
                    cleanedText = o.optString("cleanedText"),
                    appPackage = o.optString("appPackage"),
                    styleProfile = StyleProfile.entries.find { it.name == o.optString("styleProfile") }
                        ?: StyleProfile.BALANCED,
                    engineUsed = EngineId.entries.find { it.name == o.optString("engineUsed") }
                        ?: EngineId.ANDROID_SPEECH,
                    fillersRemoved = o.optInt("fillersRemoved", 0),
                    correctionsApplied = o.optInt("correctionsApplied", 0),
                    durationMs = o.optLong("durationMs", 0L),
                    stopToInsertMs = o.optLong("stopToInsertMs", 0L)
                )
            }
        }.getOrDefault(emptyList())

        return if (policy == RetentionPolicy.AUTO_DELETE_24H) {
            val filtered = list.filter { now - it.timestampMs <= ONE_DAY_MS }
            if (filtered.size != list.size) saveHistory(filtered)
            filtered
        } else list
    }

    fun recordSession(item: HistoryItem) {
        saveLastTranscription(item.cleanedText)
        val wordCount = item.cleanedText.split(Regex("\\s+")).count { it.isNotEmpty() }.toLong()
        val stats = getStats()
        saveStats(
            stats.copy(
                totalWords = stats.totalWords + wordCount,
                totalFillersRemoved = stats.totalFillersRemoved + item.fillersRemoved,
                totalCorrections = stats.totalCorrections + item.correctionsApplied,
                totalSessions = stats.totalSessions + 1,
                totalDurationMs = stats.totalDurationMs + item.durationMs.coerceAtLeast(500L),
                lastLatencyMs = item.stopToInsertMs
            )
        )

        if (getSettings().retentionPolicy == RetentionPolicy.OFF) return
        val current = getHistory().toMutableList()
        current.add(0, item)
        saveHistory(current.take(MAX_HISTORY_ITEMS))
    }

    private fun saveHistory(items: List<HistoryItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("timestampMs", item.timestampMs)
                put("rawText", item.rawText)
                put("cleanedText", item.cleanedText)
                put("appPackage", item.appPackage)
                put("styleProfile", item.styleProfile.name)
                put("engineUsed", item.engineUsed.name)
                put("fillersRemoved", item.fillersRemoved)
                put("correctionsApplied", item.correctionsApplied)
                put("durationMs", item.durationMs)
                put("stopToInsertMs", item.stopToInsertMs)
            })
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun getStats(): FlowStats {
        val raw = prefs.getString(KEY_STATS, null) ?: return FlowStats()
        return runCatching {
            val o = JSONObject(raw)
            FlowStats(
                totalWords = o.optLong("totalWords", 0L),
                totalFillersRemoved = o.optLong("totalFillersRemoved", 0L),
                totalCorrections = o.optLong("totalCorrections", 0L),
                totalSessions = o.optLong("totalSessions", 0L),
                totalDurationMs = o.optLong("totalDurationMs", 0L),
                lastLatencyMs = o.optLong("lastLatencyMs", 0L)
            )
        }.getOrDefault(FlowStats())
    }

    private fun saveStats(s: FlowStats) {
        val o = JSONObject().apply {
            put("totalWords", s.totalWords)
            put("totalFillersRemoved", s.totalFillersRemoved)
            put("totalCorrections", s.totalCorrections)
            put("totalSessions", s.totalSessions)
            put("totalDurationMs", s.totalDurationMs)
            put("lastLatencyMs", s.lastLatencyMs)
        }
        prefs.edit().putString(KEY_STATS, o.toString()).apply()
    }

    fun recordLatencyLog(entry: LatencyLogEntry) {
        val current = getLatencyLog().toMutableList()
        current.add(0, entry)
        prefs.edit().putString(KEY_LATENCY_LOG, LatencyLogEntry.serialize(current)).apply()
    }

    fun getLatencyLog(): List<LatencyLogEntry> =
        LatencyLogEntry.parse(prefs.getString(KEY_LATENCY_LOG, null))

    fun clearLatencyLog() {
        prefs.edit().remove(KEY_LATENCY_LOG).apply()
    }
}
