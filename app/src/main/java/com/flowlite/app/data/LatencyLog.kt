package com.flowlite.app.data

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
    val insertMethod: String
) {
    fun toJsonString(): String {
        val escEngine = escape(engine)
        val escModel = escape(modelId)
        val escMethod = escape(insertMethod)
        return """{"ts":$timestampMs,"engine":"$escEngine","modelId":"$escModel","threads":$threads,"audioMs":$audioDurationMs,"partialWaitMs":$partialWaitMs,"stopToInsertMs":$stopToInsertMs,"insertMethod":"$escMethod"}"""
    }

    companion object {
        const val MAX_ENTRIES = 50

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

        fun serialize(entries: List<LatencyLogEntry>): String =
            entries.take(MAX_ENTRIES).joinToString(prefix = "[", postfix = "]", separator = ",") { it.toJsonString() }

        fun parse(raw: String?): List<LatencyLogEntry> {
            if (raw.isNullOrBlank()) return emptyList()
            val objRegex = Regex("""\{[^{}]*\}""")
            return runCatching {
                objRegex.findAll(raw).map { m ->
                    val o = m.value
                    LatencyLogEntry(
                        timestampMs = extractLong(o, "ts"),
                        engine = extractString(o, "engine"),
                        modelId = extractString(o, "modelId"),
                        threads = extractLong(o, "threads").toInt(),
                        audioDurationMs = extractLong(o, "audioMs"),
                        partialWaitMs = extractLong(o, "partialWaitMs"),
                        stopToInsertMs = extractLong(o, "stopToInsertMs"),
                        insertMethod = extractString(o, "insertMethod")
                    )
                }.toList()
            }.getOrDefault(emptyList())
        }
    }
}
