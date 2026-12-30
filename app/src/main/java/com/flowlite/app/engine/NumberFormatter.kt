package com.flowlite.app.engine

/**
 * Deterministic spoken-number-to-digits formatter (zero AI).
 * Handles:
 * - Years: "twenty twenty six" -> 2026, "nineteen ninety nine" -> 1999, "two thousand twenty four" -> 2024
 * - Times: "three thirty pm" -> 3:30 pm, "five o'clock" -> 5:00
 * - Decimals: "three point one four" -> 3.14, "two point five" -> 2.5
 * - Phone numbers: 7 to 12 spoken single digits -> contiguous digits (e.g. 9876543210)
 */
object NumberFormatter {

    private val ONES = mapOf(
        "zero" to 0, "oh" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9
    )

    private val TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )

    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )

    private val HOUR_MAP: Map<String, Int> = ONES.filterKeys { it != "zero" && it != "oh" } +
        mapOf("ten" to 10, "eleven" to 11, "twelve" to 12)

    private val DIGIT_WORD_PATTERN = "(?:zero|oh|one|two|three|four|five|six|seven|eight|nine)"
    private val PHONE_REGEX = Regex("\\b($DIGIT_WORD_PATTERN(?:[\\s-]+$DIGIT_WORD_PATTERN){6,11})\\b", RegexOption.IGNORE_CASE)

    private val DECIMAL_REGEX = Regex(
        "\\b((?:zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:\\s+(?:one|two|three|four|five|six|seven|eight|nine))?)\\s+point\\s+($DIGIT_WORD_PATTERN(?:\\s+$DIGIT_WORD_PATTERN){0,5})\\b",
        RegexOption.IGNORE_CASE
    )

    private val YEAR_2000_REGEX = Regex(
        "\\btwo\\s+thousand(?:\\s+and)?\\s+((?:twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[\\s-]+(?:one|two|three|four|five|six|seven|eight|nine))?|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|one|two|three|four|five|six|seven|eight|nine)\\b",
        RegexOption.IGNORE_CASE
    )

    private val YEAR_CENTURY_REGEX = Regex(
        "\\b(nineteen|twenty)\\s+(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[\\s-]+(one|two|three|four|five|six|seven|eight|nine))?\\b(?!\\s+(?:vision|hindsight|clarity|focus|eyesight)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val YEAR_TEENS_REGEX = Regex(
        "\\b(nineteen|twenty)\\s+(ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen)\\b",
        RegexOption.IGNORE_CASE
    )

    private val TIME_HALF_REGEX = Regex(
        "\\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\s+(ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty)(?:[\\s-]+(one|two|three|four|five|six|seven|eight|nine))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)\\b",
        RegexOption.IGNORE_CASE
    )

    private val TIME_OCLOCK_REGEX = Regex(
        "\\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\s+o['\\s]?clock\\b",
        RegexOption.IGNORE_CASE
    )

    fun format(input: String): String {
        var text = input

        // 1) Phone numbers (7-12 contiguous spoken digits)
        text = PHONE_REGEX.replace(text) { m ->
            val words = m.groupValues[1].lowercase().split(Regex("[\\s-]+"))
            words.joinToString("") { ONES[it]?.toString() ?: it }
        }

        // 2) Years
        text = YEAR_2000_REGEX.replace(text) { m ->
            val tail = parseSmallNumber(m.groupValues[1]) ?: return@replace m.value
            (2000 + tail).toString()
        }
        text = YEAR_CENTURY_REGEX.replace(text) { m ->
            val century = if (m.groupValues[1].equals("nineteen", ignoreCase = true)) 1900 else 2000
            val tenVal = TENS[m.groupValues[2].lowercase()] ?: return@replace m.value
            val oneVal = if (m.groupValues[3].isNotEmpty()) ONES[m.groupValues[3].lowercase()] ?: 0 else 0
            (century + tenVal + oneVal).toString()
        }
        text = YEAR_TEENS_REGEX.replace(text) { m ->
            val century = if (m.groupValues[1].equals("nineteen", ignoreCase = true)) 1900 else 2000
            val teenVal = TEENS[m.groupValues[2].lowercase()] ?: return@replace m.value
            (century + teenVal).toString()
        }

        // 3) Times
        text = TIME_HALF_REGEX.replace(text) { m ->
            val hr = HOUR_MAP[m.groupValues[1].lowercase()] ?: return@replace m.value
            val minBase = (TEENS[m.groupValues[2].lowercase()] ?: TENS[m.groupValues[2].lowercase()])
                ?: return@replace m.value
            val minOne = if (m.groupValues[3].isNotEmpty()) ONES[m.groupValues[3].lowercase()] ?: 0 else 0
            val mins = (minBase + minOne).coerceIn(0, 59)
            val mer = m.groupValues[4].lowercase().replace(".", "")
            "$hr:${"%02d".format(mins)} $mer"
        }
        text = TIME_OCLOCK_REGEX.replace(text) { m ->
            val hr = HOUR_MAP[m.groupValues[1].lowercase()] ?: return@replace m.value
            "$hr:00"
        }

        // 4) Decimals
        text = DECIMAL_REGEX.replace(text) { m ->
            val intPart = parseSmallNumber(m.groupValues[1]) ?: return@replace m.value
            val fracDigits = m.groupValues[2].lowercase().split(Regex("\\s+"))
                .joinToString("") { ONES[it]?.toString() ?: it }
            "$intPart.$fracDigits"
        }

        return text
    }

    private fun parseSmallNumber(raw: String): Int? {
        val parts = raw.trim().lowercase().split(Regex("[\\s-]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts.size == 1) {
            return ONES[parts[0]] ?: TEENS[parts[0]] ?: TENS[parts[0]]
        }
        val first = TENS[parts[0]] ?: return null
        val second = ONES[parts[1]] ?: return null
        return first + second
    }
}
