package com.flowlite.app.engine

import com.flowlite.app.model.DictionaryEntry
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.model.ProcessingResult
import com.flowlite.app.model.StyleProfile
import com.flowlite.app.model.VoiceSnippet
import java.util.Locale

/**
 * 10-Stage ZERO-AI Deterministic Dictation Cleanup Engine (v3.0.0).
 *
 * Upgraded with:
 * - Strict must-not-change false-positive guards (e.g. "the trial period ends Friday",
 *   "delete that file", "never mind the cost", "she had had enough", "when I get home I'll call").
 * - NumberFormatter (years, times, decimals, phone numbers).
 * - Full Kannada Unicode (\u0C80-\u0CFF) pass-through safety.
 */
class DictationProcessor {

    companion object {
        private val ENGLISH_FILLER_PHRASES = listOf(
            "you know what i mean",
            "you know",
            "i mean",
            "sort of",
            "kind of",
            "basically",
            "literally",
            "umm+",
            "uhh+",
            "uhm+",
            "hmm+",
            "erm?",
            "um",
            "uh",
            "ah+",
            "eh+"
        )

        private val HINGLISH_FILLERS = listOf(
            "matlab",
            "acha",
            "yaar",
            "toh",
            "haan ji",
            "waise"
        )

        // Guarded spoken punctuation: never replace "period" in "trial period", "grace period", etc.
        private val SPOKEN_PUNCTUATION = listOf(
            Regex("\\b(?:new paragraph|next paragraph)\\b", RegexOption.IGNORE_CASE) to "\n\n",
            Regex("\\b(?:new line|next line|line break)\\b", RegexOption.IGNORE_CASE) to "\n",
            Regex("\\b(?:question mark)\\b", RegexOption.IGNORE_CASE) to "?",
            Regex("\\b(?:exclamation mark|exclamation point)\\b", RegexOption.IGNORE_CASE) to "!",
            Regex("\\b(?:full stop)\\b", RegexOption.IGNORE_CASE) to ".",
            Regex("(?<!\\b(?:trial|grace|time|this|that|a|the|short|long|waiting|notice|probation|billing|cooling|pay|class|school|rest|each|same|next|last|every)\\s)\\bperiod\\b(?!\\s+(?:ends|ended|starts|started|begins|began|is|was|of|for|in|at|will|has|had|lasts|lasted))", RegexOption.IGNORE_CASE) to ".",
            Regex("\\bcomma\\b", RegexOption.IGNORE_CASE) to ",",
            Regex("\\b(?:semicolon|semi colon)\\b", RegexOption.IGNORE_CASE) to ";",
            Regex("\\bcolon\\b", RegexOption.IGNORE_CASE) to ":",
            Regex("\\b(?:ellipsis|dot dot dot)\\b", RegexOption.IGNORE_CASE) to "…",
            Regex("\\b(?:open quote|start quote)\\b", RegexOption.IGNORE_CASE) to "\"",
            Regex("\\b(?:close quote|end quote)\\b", RegexOption.IGNORE_CASE) to "\"",
            Regex("\\b(?:open paren|open parenthesis)\\b", RegexOption.IGNORE_CASE) to "(",
            Regex("\\b(?:close paren|close parenthesis)\\b", RegexOption.IGNORE_CASE) to ")",
            Regex("\\b(?:em dash|long dash)\\b", RegexOption.IGNORE_CASE) to " — "
        )

        private val QUESTION_STARTERS = setOf(
            "who", "what", "where", "when", "why", "how",
            "is", "are", "was", "were", "can", "could",
            "would", "should", "will", "do", "does", "did",
            "have", "has", "may", "shall"
        )

        // Subordinating clauses starting with "when/where/how/why/if" are often statements, not questions.
        private val QUESTION_FALSE_POSITIVE_PATTERNS = listOf(
            Regex("^when\\s+i\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+we\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+you\\s+get\\s+", RegexOption.IGNORE_CASE),
            Regex("^what\\s+i\\s+", RegexOption.IGNORE_CASE),
            Regex("^what\\s+we\\s+", RegexOption.IGNORE_CASE),
            Regex("^how\\s+i\\s+", RegexOption.IGNORE_CASE),
            Regex("^where\\s+i\\s+", RegexOption.IGNORE_CASE),
            Regex("^where\\s+we\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+they\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+he\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+she\\s+", RegexOption.IGNORE_CASE),
            Regex("^when\\s+it\\s+", RegexOption.IGNORE_CASE)
        )

        // Explicit backtrack triggers only — avoids corrupting normal uses of "actually" or "what I meant"
        private val SELF_CORRECTION_TRIGGER = Regex(
            ",?\\s+(?:no\\s+actually|wait\\s+no|wait\\s+sorry|sorry\\s+no|actually\\s+no|or\\s+rather|(?<!\\b(?:what|that)\\s)i\\s+meant|no\\s+i\\s+mean)\\s+|,\\s+actually\\s+",
            RegexOption.IGNORE_CASE
        )

        // Only trigger "scratch that" / "delete that" when standalone (end of string or punctuation)
        // NEVER trigger on "delete that file", "forget that idea", "cancel that meeting", "remove that row"
        private val SCRATCH_THAT_TRIGGER = Regex(
            "\\s*(?:scratch that|delete that|forget that|remove that|cancel that)(?=$|[.!?])\\.?|(?<=,\\s)(?:scratch that|delete that|forget that|remove that|cancel that)\\b[.!?]?",
            RegexOption.IGNORE_CASE
        )

        // Only trigger "never mind" when NOT followed by an object noun ("never mind the cost")
        private val NEVER_MIND_TRIGGER = Regex(
            "^never\\s*mind\\s*[.!?]?$|\\b(?:never\\s*mind|clear all)\\s*[.!?]+",
            RegexOption.IGNORE_CASE
        )

        private val PRESERVED_DOUBLED_WORDS = setOf(
            "very", "ha", "ho", "yeah", "so", "really", "had", "that", "far", "bye", "twenty"
        )

        private val CONTRACTIONS_FIX = listOf(
            Regex("\\bi\\b") to "I",
            Regex("\\bi'm\\b", RegexOption.IGNORE_CASE) to "I'm",
            Regex("\\bi'll\\b", RegexOption.IGNORE_CASE) to "I'll",
            Regex("\\bi've\\b", RegexOption.IGNORE_CASE) to "I've",
            Regex("\\bi'd\\b", RegexOption.IGNORE_CASE) to "I'd",
            Regex("\\bdont\\b", RegexOption.IGNORE_CASE) to "don't",
            Regex("\\bcant\\b", RegexOption.IGNORE_CASE) to "can't",
            Regex("\\bwont\\b", RegexOption.IGNORE_CASE) to "won't",
            Regex("\\bdidnt\\b", RegexOption.IGNORE_CASE) to "didn't",
            Regex("\\bisnt\\b", RegexOption.IGNORE_CASE) to "isn't",
            Regex("\\barent\\b", RegexOption.IGNORE_CASE) to "aren't",
            Regex("\\bwasnt\\b", RegexOption.IGNORE_CASE) to "wasn't",
            Regex("\\bwerent\\b", RegexOption.IGNORE_CASE) to "weren't",
            Regex("\\bdoesnt\\b", RegexOption.IGNORE_CASE) to "doesn't",
            Regex("\\bshouldnt\\b", RegexOption.IGNORE_CASE) to "shouldn't",
            Regex("\\bwouldnt\\b", RegexOption.IGNORE_CASE) to "wouldn't",
            Regex("\\bcouldnt\\b", RegexOption.IGNORE_CASE) to "couldn't"
        )

        private val FORMAL_EXPANSIONS = listOf(
            Regex("\\bgonna\\b", RegexOption.IGNORE_CASE) to "going to",
            Regex("\\bwanna\\b", RegexOption.IGNORE_CASE) to "want to",
            Regex("\\bgotta\\b", RegexOption.IGNORE_CASE) to "have to",
            Regex("\\bkinda\\b", RegexOption.IGNORE_CASE) to "somewhat",
            Regex("\\bsorta\\b", RegexOption.IGNORE_CASE) to "rather",
            Regex("\\blemme\\b", RegexOption.IGNORE_CASE) to "let me",
            Regex("\\bthx\\b", RegexOption.IGNORE_CASE) to "thank you"
        )

        // Reporting verbs before "no actually" indicate quoted/reported speech, NOT a backtrack!
        private val REPORTING_VERB_NO_ACTUALLY_REGEX = Regex(
            "\\b(told\\s+(?:him|her|me|them|us|you)|said|replied|answered|asked|responded)\\s+no\\s+actually\\b",
            RegexOption.IGNORE_CASE
        )

        // Clause-level conjunction preceding "wait no" (e.g. "did you check X or wait no check Y")
        private val CONJUNCTION_BACKTRACK_REGEX = Regex(
            "\\s+(?:or|and|but)\\s+(?:wait\\s+no|no\\s+actually|sorry\\s+no)\\s+",
            RegexOption.IGNORE_CASE
        )

        private val LITERAL_NO_PREDICATE_REGEX = Regex(
            "\\b(?:is\\s+not|was\\s+not|means|said|answered|replied)\\s+no\\b",
            RegexOption.IGNORE_CASE
        )

        private val PROFESSIONAL_CONTRACTIONS = listOf(
            Regex("\\bcan't\\b", RegexOption.IGNORE_CASE) to "cannot",
            Regex("\\bwon't\\b", RegexOption.IGNORE_CASE) to "will not",
            Regex("\\bdon't\\b", RegexOption.IGNORE_CASE) to "do not",
            Regex("\\bdoesn't\\b", RegexOption.IGNORE_CASE) to "does not",
            Regex("\\bdidn't\\b", RegexOption.IGNORE_CASE) to "did not",
            Regex("\\bisn't\\b", RegexOption.IGNORE_CASE) to "is not",
            Regex("\\baren't\\b", RegexOption.IGNORE_CASE) to "are not",
            Regex("\\bwasn't\\b", RegexOption.IGNORE_CASE) to "was not",
            Regex("\\bweren't\\b", RegexOption.IGNORE_CASE) to "were not",
            Regex("\\bi'm\\b", RegexOption.IGNORE_CASE) to "I am",
            Regex("\\bi'll\\b", RegexOption.IGNORE_CASE) to "I will",
            Regex("\\bi've\\b", RegexOption.IGNORE_CASE) to "I have",
            Regex("\\bi'd\\b", RegexOption.IGNORE_CASE) to "I would",
            Regex("\\bwe're\\b", RegexOption.IGNORE_CASE) to "we are",
            Regex("\\bthey're\\b", RegexOption.IGNORE_CASE) to "they are",
            Regex("\\byou're\\b", RegexOption.IGNORE_CASE) to "you are",
            Regex("\\bit's\\b", RegexOption.IGNORE_CASE) to "it is"
        )

        private val GROUP_VOCATIVES = setOf("guys", "everyone", "everybody", "team", "folks", "all", "friends", "y'all")
        private val NON_VOCATIVE_AFTER_GREETING = setOf(
            "there", "world", "everyone", "everybody", "guys", "team", "folks", "all", "friends",
            "is", "was", "are", "to", "for", "and", "or", "my", "the", "a", "an", "in", "on", "at", "it", "this", "that"
        )

        private val PROTECTED_TOKEN_REGEX = Regex(
            "(?:https?://\\S+)|(?:[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})|(?:\\b[A-Za-z0-9-]+\\.(?:com|org|net|io|dev|in|ai|js|ts|kt|py|md|json|xml|pdf|edu|gov)\\b)",
            RegexOption.IGNORE_CASE
        )

        fun capitalizeSentences(input: String): String {
            if (input.isEmpty()) return input
            val placeholders = mutableListOf<String>()
            val masked = PROTECTED_TOKEN_REGEX.replace(input) { m ->
                val idx = placeholders.size
                placeholders.add(m.value)
                "FLCAPPROT${idx}END"
            }
            val sb = StringBuilder(masked.length)
            var capNext = true
            for (i in masked.indices) {
                val ch = masked[i]
                if (capNext && ch in 'a'..'z') {
                    sb.append(ch.uppercaseChar())
                    capNext = false
                } else {
                    sb.append(ch)
                    if (capNext && (ch in 'A'..'Z' || ch.isDigit())) {
                        capNext = false
                    }
                }
                if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                    capNext = true
                }
            }
            var out = sb.toString()
            placeholders.forEachIndexed { idx, value ->
                out = out.replace("FLCAPPROT${idx}END", value, ignoreCase = true)
            }
            return out
        }

        private fun isKannadaChar(c: Char): Boolean = c in '\u0C80'..'\u0CFF'
    }

    fun process(
        rawText: String,
        settings: FlowSettings = FlowSettings(),
        dictionary: List<DictionaryEntry> = defaultDictionary(),
        snippets: List<VoiceSnippet> = defaultSnippets(),
        styleOverride: StyleProfile? = null
    ): ProcessingResult {
        val style = styleOverride ?: settings.defaultStyle
        val stages = mutableListOf<String>()
        var fillersRemoved = 0
        var correctionsApplied = 0

        // Stage 1: Raw whitespace normalization
        var text = rawText.replace(Regex("[\\u00A0\\t]+"), " ")
            .replace(Regex(" {2,}"), " ")
            .trim()
        if (text.isEmpty()) {
            return ProcessingResult(rawText, "", 0, 0, style, stages)
        }
        stages.add("normalize")

        val isKannadaMode = settings.languageTag.startsWith("kn", ignoreCase = true) ||
            text.any(::isKannadaChar)

        if (isKannadaMode) {
            // Preserve Kannada & mixed Kannada-English text verbatim; only run safe user dictionary/snippets
            if (settings.enableSnippets && snippets.isNotEmpty()) {
                val (afterSnippets, count) = applySnippets(text, snippets)
                if (count > 0) {
                    text = afterSnippets
                    stages.add("snippets($count)")
                }
            }
            if (settings.enableDictionary && dictionary.isNotEmpty()) {
                val (afterDict, count) = applyDictionary(text, dictionary)
                if (count > 0) {
                    text = afterDict
                    stages.add("dictionary($count)")
                }
            }
            stages.add("kannada-passthrough")
            return ProcessingResult(
                rawText = rawText,
                cleanedText = text.trim(),
                fillersRemoved = 0,
                correctionsApplied = 0,
                appliedStyle = style,
                stagesApplied = stages
            )
        }

        // Stage 2: Backtrack / Self-correction resolver (strictly guarded)
        if (settings.enableBacktrackCorrections) {
            val (afterCorrection, count) = resolveBacktracks(text)
            if (afterCorrection != text) {
                text = afterCorrection
            }
            if (count > 0) {
                correctionsApplied += count
                stages.add("backtrack($count)")
            }
            if (text.isEmpty()) {
                return ProcessingResult(rawText, "", fillersRemoved, correctionsApplied, style, stages)
            }
        }

        // Stage 3: Filler & stutter removal
        if (settings.removeFillers) {
            val (afterFillers, count) = removeFillers(text, settings.removeHinglishFillers)
            if (count > 0) {
                text = afterFillers
                fillersRemoved += count
                stages.add("fillers($count)")
            }
        }
        if (settings.removeStutters) {
            val (afterStutters, count) = removeStutters(text)
            if (count > 0) {
                text = afterStutters
                fillersRemoved += count
                stages.add("stutters($count)")
            }
        }

        // Stage 4: Voice snippet expansion
        if (settings.enableSnippets && snippets.isNotEmpty()) {
            val (afterSnippets, count) = applySnippets(text, snippets)
            if (count > 0) {
                text = afterSnippets
                stages.add("snippets($count)")
            }
        }

        // Stage 5: Developer syntax & spoken email/URL formatting
        if (settings.enableDeveloperSyntax) {
            val afterDev = applyDeveloperSyntax(text, style == StyleProfile.DEVELOPER)
            if (afterDev != text) {
                text = afterDev
                stages.add("dev-syntax")
            }
        }

        // Stage 6: Spoken punctuation & line break commands (guarded)
        if (settings.enableSmartPunctuation) {
            val afterPunct = applySpokenPunctuation(text)
            if (afterPunct != text) {
                text = afterPunct
                stages.add("spoken-punct")
            }
        }

        // Stage 7: Auto-formatted lists (run before number formatter)
        if (settings.enableListFormatting) {
            val afterList = formatLists(text)
            if (afterList != text) {
                text = afterList
                stages.add("lists")
            }
        }

        // Stage 7b: Numbers as digits (years, times, phone numbers, decimals)
        if (settings.enableNumberFormatting) {
            val afterNums = NumberFormatter.format(text)
            if (afterNums != text) {
                text = afterNums
                stages.add("numbers")
            }
        }

        // Stage 8: Personal dictionary & jargon replacement
        if (settings.enableDictionary && dictionary.isNotEmpty()) {
            val (afterDict, count) = applyDictionary(text, dictionary)
            if (count > 0) {
                text = afterDict
                stages.add("dictionary($count)")
            }
        }

        // Stage 8b: Vocative commas (e.g. "hello guys ..." -> "hello guys, ...", "hello trisha ..." -> "hello, Trisha, ...")
        if (settings.enableSmartPunctuation) {
            val afterVocative = applyVocativePunctuation(text)
            if (afterVocative != text) {
                text = afterVocative
                stages.add("vocative")
            }
        }

        // Stage 9: Contraction fixes & per-app style rules (quoted spans protected!)
        text = fixContractions(text)
        text = applyStyleProfile(text, style)
        stages.add("style(${style.name.lowercase(Locale.ROOT)})")

        // Stage 10: Cleanup spacing, smart capitalization & terminal punctuation
        text = cleanPunctuationSpacing(text)
        text = if (style != StyleProfile.DEVELOPER) {
            capitalizeSentences(text)
        } else {
            capitalizeNonCodeSentences(text)
        }
        if (settings.enableSmartPunctuation) {
            text = ensureTerminalPunctuation(text, style)
        }

        return ProcessingResult(
            rawText = rawText,
            cleanedText = text.trim(),
            fillersRemoved = fillersRemoved,
            correctionsApplied = correctionsApplied,
            appliedStyle = style,
            stagesApplied = stages
        )
    }

    private fun resolveBacktracks(input: String): Pair<String, Int> {
        var text = input
        var count = 0

        // Only clear when "never mind" is standalone, NOT "never mind the cost"
        if (NEVER_MIND_TRIGGER.containsMatchIn(text)) {
            val matches = NEVER_MIND_TRIGGER.findAll(text).toList()
            val last = matches.last()
            val after = text.substring(last.range.last + 1).trim()
            return after to 1
        }

        // Guarded "scratch that" / "delete that" (never fires on "delete that file")
        while (true) {
            val match = SCRATCH_THAT_TRIGGER.find(text) ?: break
            val before = text.substring(0, match.range.first).trim()
            val after = text.substring(match.range.last + 1).trim()
            val trimmedBefore = if (before.isNotEmpty()) {
                val lastSep = maxOf(
                    before.lastIndexOf('.'),
                    before.lastIndexOf('!'),
                    before.lastIndexOf('?'),
                    before.lastIndexOf(',')
                )
                if (lastSep >= 0) before.substring(0, lastSep + 1).trim() else ""
            } else ""
            text = listOf(trimmedBefore, after).filter { it.isNotEmpty() }.joinToString(" ")
            count++
        }

        // False-positive guard: reporting verb + "no actually" (e.g. "I told him no actually ...")
        // Preserve the clause and only insert a natural comma after "no".
        if (REPORTING_VERB_NO_ACTUALLY_REGEX.containsMatchIn(text)) {
            text = REPORTING_VERB_NO_ACTUALLY_REGEX.replace(text) { m ->
                "${m.groupValues[1]} no, actually"
            }
            return text to 0
        }

        // Clause-level conjunction + soft backtrack (e.g. "hello trisha did you check the pull request or wait no check the issue tracker instead")
        val conjMatch = CONJUNCTION_BACKTRACK_REGEX.find(text)
        if (conjMatch != null) {
            val left = text.substring(0, conjMatch.range.first).trim()
            val right = text.substring(conjMatch.range.last + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                val leftWords = left.split(Regex("\\s+")).filter { it.isNotEmpty() }
                val hasQuestionAux = leftWords.any {
                    it.lowercase(Locale.ROOT) in setOf("did", "do", "does", "can", "could", "would", "should", "is", "are", "was", "were", "will", "have", "has")
                }
                val sep = when {
                    left.last() in listOf('.', '?', '!') -> ""
                    hasQuestionAux -> "?"
                    else -> "."
                }
                val capRight = right.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                return "$left$sep $capRight" to 1
            }
        }

        // Explicit self-correction triggers (skipped when preceding word is a literal negated predicate)
        var safety = 0
        while (safety++ < 5) {
            val match = SELF_CORRECTION_TRIGGER.find(text) ?: break
            val leftRaw = text.substring(0, match.range.first).trimEnd(',', ';', ' ')
            if (LITERAL_NO_PREDICATE_REGEX.containsMatchIn(leftRaw)) {
                break
            }
            val rightRaw = text.substring(match.range.last + 1).trimStart(',', ' ')
            if (rightRaw.isEmpty()) {
                text = leftRaw
                count++
                break
            }
            val leftWords = leftRaw.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val rightWords = rightRaw.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (leftWords.isEmpty()) {
                text = rightRaw
                count++
                continue
            }
            val replaceCount = estimateReplacedTokens(leftWords, rightWords.first().trimEnd(',', '.', '!', '?'))
            val keptLeft = leftWords.dropLast(replaceCount).joinToString(" ")
            text = if (keptLeft.isEmpty()) rightRaw else "$keptLeft $rightRaw"
            count++
        }

        return text.replace(Regex(" {2,}"), " ").trim() to count
    }

    private fun estimateReplacedTokens(leftWords: List<String>, replacementFirstWord: String): Int {
        val lastLeft = leftWords.last().trimEnd(',', '.', '!', '?')
        val days = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "today", "tomorrow", "yesterday")
        val timePattern = Regex("^\\d{1,2}(?::\\d{2})?(?:am|pm)?$", RegexOption.IGNORE_CASE)

        val lastLower = lastLeft.lowercase(Locale.ROOT)
        val spokenTimeWords = setOf(
            "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
            "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "oh", "o", "hundred", "oclock", "o'clock"
        )
        if (lastLower in setOf("am", "pm") && leftWords.size >= 2) {
            val prev1 = leftWords[leftWords.size - 2].trimEnd(',', '.', '!', '?').lowercase(Locale.ROOT)
            if (prev1.matches(Regex("\\d{1,2}(?::\\d{2})?"))) {
                return 2
            }
            if (prev1 in spokenTimeWords) {
                var drop = 2
                var idx = leftWords.size - 3
                while (idx >= 0 && drop < 4) {
                    val w = leftWords[idx].trimEnd(',', '.', '!', '?').lowercase(Locale.ROOT)
                    if (w in spokenTimeWords) {
                        drop++
                        idx--
                    } else {
                        break
                    }
                }
                return drop
            }
        }
        if (timePattern.matches(replacementFirstWord) && timePattern.matches(lastLeft)) return 1
        if (replacementFirstWord.lowercase(Locale.ROOT) in days && lastLower in days) return 1
        return 1
    }

    private fun removeFillers(input: String, includeHinglish: Boolean): Pair<String, Int> {
        var text = input
        var count = 0

        val phrases = if (includeHinglish) ENGLISH_FILLER_PHRASES + HINGLISH_FILLERS else ENGLISH_FILLER_PHRASES
        for (phrase in phrases) {
            val regex = Regex("(?<=^|[\\s,;(])$phrase(?=$|[\\s,;:.!?])", RegexOption.IGNORE_CASE)
            val matches = regex.findAll(text).count()
            if (matches > 0) {
                count += matches
                text = regex.replace(text, " ")
            }
        }

        // Conservative context-guarded filler "like":
        // - Strip when bracketed by commas (", like,")
        // - Strip when acting as an approximator before a number/quantifier ("have like three servers")
        // - NEVER strip after subject/aux/adverb/sense verbs ("I like", "looks like a", "sounds like", etc.)
        val fillerLike = Regex(
            "(?<=,\\s)like(?=,\\s)|(?<=\\b(?:have|has|had|got|about|maybe|takes?|took|need|needs|want|wants|see|saw|found)\\s)like(?=\\s+(?:\\d+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|twenty|thirty|forty|fifty|hundred|thousand|million|a\\s+few|a\\s+hundred|several|some)\\b)",
            RegexOption.IGNORE_CASE
        )
        val likeMatches = fillerLike.findAll(text).count()
        if (likeMatches > 0) {
            count += likeMatches
            text = fillerLike.replace(text, "")
        }

        text = text.replace(Regex(",\\s*,"), ",")
            .replace(Regex("^[,\\s]+"), "")
            .replace(Regex(" {2,}"), " ")
            .trim()
        return text to count
    }

    private fun removeStutters(input: String): Pair<String, Int> {
        val stutterRegex = Regex("\\b([a-zA-Z]+)(?:\\s+\\1\\b)+", RegexOption.IGNORE_CASE)
        var count = 0
        val out = stutterRegex.replace(input) { match ->
            val word = match.groupValues[1]
            if (word.lowercase(Locale.ROOT) in PRESERVED_DOUBLED_WORDS) {
                match.value
            } else {
                val repeats = match.value.split(Regex("\\s+")).size - 1
                count += repeats
                word
            }
        }
        return out to count
    }

    private fun applySnippets(input: String, snippets: List<VoiceSnippet>): Pair<String, Int> {
        var text = input
        var count = 0
        for (snippet in snippets.sortedByDescending { it.trigger.length }) {
            if (snippet.trigger.isBlank()) continue
            val regex = Regex("\\b${Regex.escape(snippet.trigger.trim())}\\b", RegexOption.IGNORE_CASE)
            val matches = regex.findAll(text).count()
            if (matches > 0) {
                count += matches
                text = regex.replace(text, Regex.escapeReplacement(snippet.expansion))
            }
        }
        return text to count
    }

    private fun applyDeveloperSyntax(input: String, aggressiveDev: Boolean): String {
        var text = input
        val emailRegex = Regex(
            "\\b([a-zA-Z0-9]+)(?:\\s+dot\\s+([a-zA-Z0-9]+))?\\s+at\\s+([a-zA-Z0-9-]+)\\s+dot\\s+(com|org|net|io|dev|in|co\\.in|ai|edu|gov)\\b",
            RegexOption.IGNORE_CASE
        )
        text = emailRegex.replace(text) { m ->
            val local = if (m.groupValues[2].isNotEmpty()) "${m.groupValues[1]}.${m.groupValues[2]}" else m.groupValues[1]
            "${local.lowercase(Locale.ROOT)}@${m.groupValues[3].lowercase(Locale.ROOT)}.${m.groupValues[4].lowercase(Locale.ROOT)}"
        }

        val stopWords = "(?!\\b(?:and|or|then|with|about|for|to|in|on|at|camel|snake|kebab|constant|comma|period)\\b)"
        val identGroup = "([a-zA-Z]+(?:\\s+$stopWords[a-zA-Z0-9]+){0,4})"
        text = Regex("\\bcamel case\\s+$identGroup", RegexOption.IGNORE_CASE).replace(text) { m ->
            val words = m.groupValues[1].trim().split(Regex("\\s+"))
            words.mapIndexed { idx, w ->
                val lower = w.lowercase(Locale.ROOT)
                if (idx == 0) lower else lower.replaceFirstChar { it.uppercaseChar() }
            }.joinToString("")
        }
        text = Regex("\\bsnake case\\s+$identGroup", RegexOption.IGNORE_CASE).replace(text) { m ->
            m.groupValues[1].trim().split(Regex("\\s+")).joinToString("_") { it.lowercase(Locale.ROOT) }
        }
        text = Regex("\\bkebab case\\s+$identGroup", RegexOption.IGNORE_CASE).replace(text) { m ->
            m.groupValues[1].trim().split(Regex("\\s+")).joinToString("-") { it.lowercase(Locale.ROOT) }
        }
        text = Regex("\\bconstant case\\s+$identGroup", RegexOption.IGNORE_CASE).replace(text) { m ->
            m.groupValues[1].trim().split(Regex("\\s+")).joinToString("_") { it.uppercase(Locale.ROOT) }
        }

        if (aggressiveDev) {
            // Convert spoken "user id underscore count" -> "user_id_count" (and "foo underscore bar" -> "foo_bar")
            text = Regex("\\b([a-zA-Z]+(?:\\s+(?!and|or|the|is|are|was|were|called|named|to|in|on|for|with|a|an)[a-zA-Z0-9]+){0,2})\\s+underscore\\s+([a-zA-Z0-9]+)\\b", RegexOption.IGNORE_CASE)
                .replace(text) { m ->
                    val prefixWords = m.groupValues[1].trim().split(Regex("\\s+"))
                    val last = m.groupValues[2].trim().lowercase(Locale.ROOT)
                    // Only join the trailing identifier words (skip leading prose like "called")
                    val leadIdx = prefixWords.indexOfLast {
                        it.lowercase(Locale.ROOT) in setOf("called", "named", "is", "are", "was", "were", "the", "a", "an", "variable", "field", "function", "method", "column", "key", "flag")
                    }
                    val prose = if (leadIdx >= 0) prefixWords.subList(0, leadIdx + 1).joinToString(" ") + " " else ""
                    val identParts = if (leadIdx >= 0) prefixWords.subList(leadIdx + 1, prefixWords.size) else prefixWords
                    if (identParts.isEmpty()) m.value
                    else prose + (identParts.map { it.lowercase(Locale.ROOT) } + last).joinToString("_")
                }
            text = Regex("\\s+forward slash\\s+", RegexOption.IGNORE_CASE).replace(text, "/")
            text = Regex("\\bdot\\s+(kt|java|py|ts|tsx|js|jsx|json|xml|md|yaml|yml|sql|sh|html|css)\\b", RegexOption.IGNORE_CASE)
                .replace(text) { ".${it.groupValues[1].lowercase(Locale.ROOT)}" }
        }
        return text
    }

    private fun applySpokenPunctuation(input: String): String {
        var text = input
        for ((regex, symbol) in SPOKEN_PUNCTUATION) {
            text = regex.replace(text, symbol)
        }
        return text
    }

    private fun formatLists(input: String): String {
        val text = input
        if (Regex("\\b(?:bullet|bullet point)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            val parts = text.split(Regex("\\s*(?:\\bbullet point\\b|\\bbullet\\b|\\bnext item\\b)\\s*", RegexOption.IGNORE_CASE))
                .map { it.trim().trimEnd(',', '.') }
            if (parts.size >= 3) {
                val intro = parts.first().trim()
                val items = parts.drop(1).filter { it.isNotEmpty() }.map { "• ${capitalizeFirst(it)}" }
                return if (intro.isNotEmpty()) "$intro\n${items.joinToString("\n")}" else items.joinToString("\n")
            }
        }

        val explicitNumbers = Regex("(?:^|\\s)(1)[.)]?\\s+(.+?)\\s+(2)[.)]?\\s+(.+?)(?:\\s+(3)[.)]?\\s+(.+?))?(?:\\s+(4)[.)]?\\s+(.+?))?$")
        explicitNumbers.find(text)?.let { m ->
            val intro = text.substring(0, m.range.first).trim()
            val items = mutableListOf<String>()
            items.add("1. ${capitalizeFirst(m.groupValues[2].trim().trimEnd(',', '.'))}")
            items.add("2. ${capitalizeFirst(m.groupValues[4].trim().trimEnd(',', '.'))}")
            if (m.groupValues[6].isNotEmpty()) items.add("3. ${capitalizeFirst(m.groupValues[6].trim().trimEnd(',', '.'))}")
            if (m.groupValues[8].isNotEmpty()) items.add("4. ${capitalizeFirst(m.groupValues[8].trim().trimEnd(',', '.'))}")
            return if (intro.isNotEmpty()) "$intro\n${items.joinToString("\n")}" else items.joinToString("\n")
        }

        val wordNumbers = Regex("^(.*?)\\bone\\s+([^,;.]+?)[,;.]?\\s+two\\s+([^,;.]+?)[,;.]?\\s+three\\s+([^,;.]+?)$", RegexOption.IGNORE_CASE)
        wordNumbers.find(text)?.let { m ->
            val intro = m.groupValues[1].trim()
            val items = listOf(
                "1. ${capitalizeFirst(m.groupValues[2].trim())}",
                "2. ${capitalizeFirst(m.groupValues[3].trim())}",
                "3. ${capitalizeFirst(m.groupValues[4].trim())}"
            )
            return if (intro.isNotEmpty()) "$intro\n${items.joinToString("\n")}" else items.joinToString("\n")
        }
        return text
    }

    private fun applyDictionary(input: String, dictionary: List<DictionaryEntry>): Pair<String, Int> {
        var text = input
        var count = 0
        for (entry in dictionary.sortedByDescending { it.spoken.length }) {
            if (entry.spoken.isBlank()) continue
            val options = if (entry.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            val regex = Regex("\\b${Regex.escape(entry.spoken.trim())}\\b", options)
            val matches = regex.findAll(text).count()
            if (matches > 0) {
                count += matches
                text = regex.replace(text, Regex.escapeReplacement(entry.replacement))
            }
        }
        return text to count
    }

    private fun fixContractions(input: String): String {
        var text = input
        for ((regex, rep) in CONTRACTIONS_FIX) {
            text = regex.replace(text, rep)
        }
        return text
    }

    private fun applyVocativePunctuation(input: String): String {
        val m = Regex("^(hello|hi|hey)\\s+([A-Za-z']+)(?=\\s+[^,;.!?])", RegexOption.IGNORE_CASE).find(input)
            ?: return input
        val greeting = m.groupValues[1]
        val addressee = m.groupValues[2]
        val lowerAddr = addressee.lowercase(Locale.ROOT)
        val rest = input.substring(m.range.last + 1)
        if (lowerAddr in GROUP_VOCATIVES) {
            // "hello guys what are you doing?" -> "hello guys, what are you doing?"
            return "$greeting $addressee,$rest"
        }
        if (lowerAddr in NON_VOCATIVE_AFTER_GREETING) {
            return input
        }
        // "hello trisha did you check ..." -> "hello, Trisha, did you check ..."
        val capName = addressee.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        return "$greeting, $capName,$rest"
    }

    private fun applyStyleProfile(input: String, style: StyleProfile): String {
        var text = input
        return when (style) {
            StyleProfile.PROFESSIONAL -> {
                // Protect quoted spans so verbatim quotes like "I don't want to go." stay untouched!
                val quoteMask = mutableListOf<String>()
                text = Regex("\"[^\"]*\"").replace(text) { m ->
                    val idx = quoteMask.size
                    quoteMask.add(m.value)
                    "FLQUOTEPROT${idx}END"
                }
                for ((regex, rep) in FORMAL_EXPANSIONS) {
                    text = regex.replace(text, rep)
                }
                for ((regex, rep) in PROFESSIONAL_CONTRACTIONS) {
                    text = regex.replace(text, rep)
                }
                quoteMask.forEachIndexed { idx, value ->
                    text = text.replace("FLQUOTEPROT${idx}END", value)
                }
                text
            }
            else -> text
        }
    }

    private fun cleanPunctuationSpacing(input: String): String {
        val placeholders = mutableListOf<String>()
        var text = PROTECTED_TOKEN_REGEX.replace(input) { m ->
            val idx = placeholders.size
            placeholders.add(m.value)
            "FLPROTTOKEN${idx}END"
        }
        text = text
            .replace(Regex(" +([,.!?;:])"), "$1")
            .replace(Regex("([,.!?;:])(?=[A-Za-z0-9])"), "$1 ")
            .replace(Regex("\\.{2,}(?!\\.)"), ".")
            .replace(Regex("\\(\\s+"), "(")
            .replace(Regex("\\s+\\)"), ")")
            .replace(Regex("\"\\s*([^\"]*?)\\s*\""), "\"$1\"")
            .replace(Regex(" *\\n *"), "\n")
            .replace(Regex(" {2,}"), " ")
            .trim()
        placeholders.forEachIndexed { idx, value ->
            text = text.replace("FLPROTTOKEN${idx}END", value)
        }
        return text
    }

    private fun capitalizeNonCodeSentences(input: String): String {
        val tokens = input.split(" ")
        if (tokens.isEmpty()) return input
        return tokens.mapIndexed { idx, token ->
            if (idx == 0 && !token.contains("_") && !token.contains("-") && !token.contains("/") &&
                token.none { it.isUpperCase() }
            ) {
                token.replaceFirstChar { it.uppercaseChar() }
            } else token
        }.joinToString(" ")
    }

    private fun ensureTerminalPunctuation(input: String, style: StyleProfile): String {
        if (input.isEmpty()) return input
        if (input.contains("\n")) return input
        val last = input.last()
        if (last in listOf('.', '!', '?', '…', ':')) return input
        // Do not append an extra period after a sentence that already closes with ." / !" / ?"
        if (last == '"' && input.length >= 2 && input[input.length - 2] in listOf('.', '!', '?', '…')) {
            return input
        }

        val firstWord = input.trimStart().split(Regex("\\s+")).firstOrNull()?.lowercase(Locale.ROOT) ?: ""
        val looksLikeStatement = QUESTION_FALSE_POSITIVE_PATTERNS.any { it.containsMatchIn(input.trimStart()) }
        val isQuestion = !looksLikeStatement && firstWord in QUESTION_STARTERS && input.split(Regex("\\s+")).size >= 3
        if (isQuestion) return "$input?"

        if (style == StyleProfile.CASUAL && input.length < 48) {
            return input
        }
        return "$input."
    }

    private fun capitalizeFirst(s: String): String {
        if (s.isEmpty()) return s
        return s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    fun defaultDictionary(): List<DictionaryEntry> = listOf(
        DictionaryEntry("super base", "Supabase"),
        DictionaryEntry("post gres", "PostgreSQL"),
        DictionaryEntry("postgres", "PostgreSQL"),
        DictionaryEntry("wispr", "Wispr"),
        DictionaryEntry("whisper flow", "Wispr Flow"),
        DictionaryEntry("flow lite", "FlowLite"),
        DictionaryEntry("github", "GitHub"),
        DictionaryEntry("git hub", "GitHub"),
        DictionaryEntry("youtube", "YouTube"),
        DictionaryEntry("whatsapp", "WhatsApp"),
        DictionaryEntry("whats app", "WhatsApp"),
        DictionaryEntry("type script", "TypeScript"),
        DictionaryEntry("java script", "JavaScript"),
        DictionaryEntry("next js", "Next.js"),
        DictionaryEntry("vs code", "VS Code"),
        DictionaryEntry("api", "API"),
        DictionaryEntry("json", "JSON"),
        DictionaryEntry("sql", "SQL"),
        DictionaryEntry("url", "URL"),
        DictionaryEntry("pdf", "PDF"),
        DictionaryEntry("ui", "UI"),
        DictionaryEntry("ux", "UX")
    )

    fun defaultSnippets(): List<VoiceSnippet> = listOf(
        VoiceSnippet("my email", "you@example.com"),
        VoiceSnippet("my calendar", "https://cal.com/your-name"),
        VoiceSnippet("sign off", "Best regards,\nYour Name"),
        VoiceSnippet("quick reply", "Thanks for reaching out — I'll review this and get back to you shortly.")
    )
}
