package com.flowlite.app.data

import java.util.Locale

/**
 * Privacy-preserving local latency log entry.
 * STRICTLY contains NO transcript text, audio bytes, app titles, or personal data.
 */
data class LatencyLogEntry(
    val timestampMs: Long,
    val engine: String,
    val modelId: String,
    val threads: Int,
    val audioDurationMs: Long,
    val partialWaitMs: Long,
    val stopToInsertMs: Long,
    val insertMethod: String,
    val prepMs: Long = 0L,
    val decodeMs: Long = stopToInsertMs,
    val cleanupMs: Long = 0L,
    val warmTotalMs: Long = decodeMs + cleanupMs,
    val isWarm: Boolean = true
) {
    fun toJsonString(): String {
        val escEngine = escape(engine)
        val escModel = escape(modelId)
        val escMethod = escape(insertMethod)
        return """{"ts":$timestampMs,"engine":"$escEngine","modelId":"$escModel","threads":$threads,"audioMs":$audioDurationMs,"partialWaitMs":$partialWaitMs,"stopToInsertMs":$stopToInsertMs,"insertMethod":"$escMethod","prepMs":$prepMs,"decodeMs":$decodeMs,"cleanupMs":$cleanupMs,"warmTotalMs":$warmTotalMs,"isWarm":$isWarm}"""
    }

    companion object {
        const val MAX_ENTRIES = 50
        const val ROLLING_WINDOW = 10

        /**
         * Rolling median of the last 10 warm runs (excludes cold-start model loads & VAD tail).
         * Returns 0L when no warm runs exist yet.
         */
        fun rollingMedianWarmMs(entries: List<LatencyLogEntry>, window: Int = ROLLING_WINDOW): Long {
            val warmValues = entries
                .asSequence()
                .filter { it.isWarm && it.warmTotalMs > 0L }
                .take(window)
                .map { it.warmTotalMs }
                .sorted()
                .toList()
            if (warmValues.isEmpty()) return 0L
            val mid = warmValues.size / 2
            return if (warmValues.size % 2 == 1) {
                warmValues[mid]
            } else {
                (warmValues[mid - 1] + warmValues[mid]) / 2L
            }
        }

        /**
         * Formats latency: 0 -> "—", <1000ms -> "420ms", >=1000ms -> "1.67s".
         */
        fun formatLatency(ms: Long): String = when {
            ms <= 0L -> "—"
            ms < 1000L -> "${ms}ms"
            else -> String.format(Locale.US, "%.2fs", ms / 1000.0)
        }

        private fun escape(s: String): String =
            s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

        private fun extractString(obj: String, key: String): String {
            val regex = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""")
            return regex.find(obj)?.groupValues?.get(1)
                ?.replace("\\\"", "\"")
                ?.replace("\\\\", "\\")
                .orEmpty()
        }

        private fun extractLong(obj: String, key: String): Long {
            val regex = Regex(""""$key"\s*:\s*(-?\d+)""")
            return regex.find(obj)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        }

        private fun extractBoolean(obj: String, key: String, default: Boolean): Boolean {
            val regex = Regex(""""$key"\s*:\s*(true|false)""")
            return regex.find(obj)?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: default
        }

        fun serialize(entries: List<LatencyLogEntry>): String =
            entries.take(MAX_ENTRIES).joinToString(prefix = "[", postfix = "]", separator = ",") { it.toJsonString() }

        fun parse(raw: String?): List<LatencyLogEntry> {
            if (raw.isNullOrBlank()) return emptyList()
            val objRegex = Regex("""\{[^{}]*\}""")
            return runCatching {
                objRegex.findAll(raw).map { m ->
                    val o = m.value
                    val stopMs = extractLong(o, "stopToInsertMs")
                    val decodeMs = extractLong(o, "decodeMs").takeIf { it > 0L } ?: stopMs
                    val cleanupMs = extractLong(o, "cleanupMs")
                    val warmMs = extractLong(o, "warmTotalMs").takeIf { it > 0L } ?: (decodeMs + cleanupMs)
                    LatencyLogEntry(
                        timestampMs = extractLong(o, "ts"),
                        engine = extractString(o, "engine"),
                        modelId = extractString(o, "modelId"),
                        threads = extractLong(o, "threads").toInt(),
                        audioDurationMs = extractLong(o, "audioMs"),
                        partialWaitMs = extractLong(o, "partialWaitMs"),
                        stopToInsertMs = stopMs,
                        insertMethod = extractString(o, "insertMethod"),
                        prepMs = extractLong(o, "prepMs"),
                        decodeMs = decodeMs,
                        cleanupMs = cleanupMs,
                        warmTotalMs = warmMs,
                        isWarm = extractBoolean(o, "isWarm", default = true)
                    )
                }.toList()
            }.getOrDefault(emptyList())
        }
    }
}
