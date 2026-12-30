package com.flowlite.app.engine

import com.flowlite.app.model.CommandAction
import java.util.Locale

/**
 * Deterministic Command Mode (zero AI) — instant rule-based edits
 * on already-dictated or selected text.
 */
object CommandTransformer {

    private val INFORMAL_TO_FORMAL = listOf(
        Regex("\\bgonna\\b", RegexOption.IGNORE_CASE) to "going to",
        Regex("\\bwanna\\b", RegexOption.IGNORE_CASE) to "want to",
        Regex("\\bgotta\\b", RegexOption.IGNORE_CASE) to "have to",
        Regex("\\bkinda\\b", RegexOption.IGNORE_CASE) to "somewhat",
        Regex("\\bsorta\\b", RegexOption.IGNORE_CASE) to "rather",
        Regex("\\bdunno\\b", RegexOption.IGNORE_CASE) to "do not know",
        Regex("\\blemme\\b", RegexOption.IGNORE_CASE) to "let me",
        Regex("\\basap\\b", RegexOption.IGNORE_CASE) to "as soon as possible",
        Regex("\\bthx\\b|\\bthanks\\b", RegexOption.IGNORE_CASE) to "thank you",
        Regex("\\bbtw\\b", RegexOption.IGNORE_CASE) to "by the way",
        Regex("\\bfyi\\b", RegexOption.IGNORE_CASE) to "for your information",
        Regex("\\bidk\\b", RegexOption.IGNORE_CASE) to "I do not know",
        Regex("\\bcan't\\b|\\bcant\\b", RegexOption.IGNORE_CASE) to "cannot",
        Regex("\\bdon't\\b|\\bdont\\b", RegexOption.IGNORE_CASE) to "do not",
        Regex("\\bwon't\\b|\\bwont\\b", RegexOption.IGNORE_CASE) to "will not",
        Regex("\\bi'm\\b", RegexOption.IGNORE_CASE) to "I am",
        Regex("\\bit's\\b", RegexOption.IGNORE_CASE) to "it is"
    )

    private val FORMAL_TO_CASUAL = listOf(
        Regex("\\bgoing to\\b", RegexOption.IGNORE_CASE) to "gonna",
        Regex("\\bwant to\\b", RegexOption.IGNORE_CASE) to "wanna",
        Regex("\\bdo not\\b", RegexOption.IGNORE_CASE) to "don't",
        Regex("\\bcannot\\b", RegexOption.IGNORE_CASE) to "can't",
        Regex("\\bwill not\\b", RegexOption.IGNORE_CASE) to "won't",
        Regex("\\bthank you\\b", RegexOption.IGNORE_CASE) to "thanks",
        Regex("\\bI am\\b") to "I'm",
        Regex("\\bit is\\b", RegexOption.IGNORE_CASE) to "it's"
    )

    fun apply(text: String, action: CommandAction): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""

        return when (action) {
            CommandAction.CLEAN_FILLERS -> {
                val res = DictationProcessor().process(trimmed)
                res.cleanedText
            }
            CommandAction.BULLET_LIST -> splitIntoItems(trimmed).joinToString("\n") { "• $it" }
            CommandAction.NUMBERED_LIST -> splitIntoItems(trimmed).mapIndexed { idx, item ->
                "${idx + 1}. $item"
            }.joinToString("\n")
            CommandAction.FORMAL_TONE -> {
                var out = trimmed
                for ((regex, rep) in INFORMAL_TO_FORMAL) {
                    out = regex.replace(out, rep)
                }
                DictationProcessor.capitalizeSentences(out).let {
                    if (it.isNotEmpty() && it.last() !in listOf('.', '!', '?')) "$it." else it
                }
            }
            CommandAction.CASUAL_TONE -> {
                var out = trimmed
                for ((regex, rep) in FORMAL_TO_CASUAL) {
                    out = regex.replace(out, rep)
                }
                if (out.endsWith(".") && out.count { it == '.' } == 1 && out.length < 90) {
                    out = out.dropLast(1)
                }
                out
            }
            CommandAction.TITLE_CASE -> trimmed.split(Regex("\\s+")).joinToString(" ") { word ->
                word.lowercase(Locale.ROOT).replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }
            CommandAction.UPPERCASE -> trimmed.uppercase(Locale.ROOT)
            CommandAction.LOWERCASE -> trimmed.lowercase(Locale.ROOT)
            CommandAction.SORT_LINES -> trimmed.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sortedBy { it.lowercase(Locale.ROOT) }
                .joinToString("\n")
            CommandAction.DEDUPE_LINES -> {
                val seen = LinkedHashSet<String>()
                for (line in trimmed.lines()) {
                    val clean = line.trim()
                    if (clean.isNotEmpty()) seen.add(clean)
                }
                seen.joinToString("\n")
            }
            CommandAction.WORD_COUNT -> {
                val words = trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
                val chars = trimmed.length
                val sentences = trimmed.split(Regex("[.!?]+")).count { it.isNotBlank() }
                "$words words · $sentences sentences · $chars characters"
            }
        }
    }

    private fun splitIntoItems(text: String): List<String> {
        val byLines = text.lines().map { it.trim().removePrefix("•").removePrefix("-").trim() }.filter { it.isNotEmpty() }
        if (byLines.size > 1) return byLines
        val byDelims = text.split(Regex("(?:\\s*;\\s*|\\s*,\\s*|\\.\\s+)")).map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
        return if (byDelims.isNotEmpty()) byDelims else listOf(text)
    }
}
