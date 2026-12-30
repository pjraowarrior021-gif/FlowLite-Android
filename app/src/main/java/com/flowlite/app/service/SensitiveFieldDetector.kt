package com.flowlite.app.service

import android.text.InputType

/**
 * Pure-Kotlin detector for sensitive input fields (password, OTP, PIN, MPIN, CVV, card number).
 * Checks input flags PLUS hint text, viewIdResourceName, and contentDescription with
 * delimiter/word-boundary guards so benign words like "opinion", "spine", or "pin a note"
 * are NOT false-blocked.
 */
object SensitiveFieldDetector {

    // Exact delimited tokens (e.g. otp_box, enter-otp, upi_pin, card_number, cvv, mpin)
    private val SENSITIVE_TOKEN_REGEX = Regex(
        """(^|[^a-z0-9])(otp|m\s?pin|t\s?pin|upi[\s_-]?pin|atm[\s_-]?pin|passcode|passwd|password|cvv|cvc|cvn|ccv|csc|card[\s_-]?number|card[\s_-]?no|cardnumber|credit[\s_-]?card|debit[\s_-]?card|one[\s_-]?time[\s_-]?(password|passcode|code|pin)|verification[\s_-]?code|security[\s_-]?code|auth[\s_-]?code|2fa[\s_-]?code|secret[\s_-]?key|api[\s_-]?key|private[\s_-]?key)([^a-z0-9]|$)""",
        RegexOption.IGNORE_CASE
    )

    // Matches standalone "pin" only when clearly used as a credential field (not "pin a note")
    private val STANDALONE_PIN_FIELD_REGEX = Regex(
        """(^|[^a-z0-9])(enter|your|4[\s_-]?digit|6[\s_-]?digit|wallet|bank|payment|login|app|lock|confirm|new|old|current)[\s_-]+pin([^a-z0-9]|$)|(^|[^a-z0-9])pin[\s_-]+(code|number|no|box|input|field|entry|digit|digits)([^a-z0-9]|$)|^(pin|pin_code|pin_input|pin_field|pin_box|txt_pin|et_pin|edit_pin)$""",
        RegexOption.IGNORE_CASE
    )

    fun isSensitive(
        isPassword: Boolean,
        inputType: Int,
        hintText: String? = null,
        viewIdResourceName: String? = null,
        contentDescription: String? = null
    ): Boolean {
        if (isPassword) return true

        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) return true
        }
        if (cls == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }

        val viewIdTail = viewIdResourceName?.substringAfterLast('/').orEmpty()
        val candidates = listOf(hintText.orEmpty(), viewIdTail, contentDescription.orEmpty())
        for (raw in candidates) {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) continue
            if (SENSITIVE_TOKEN_REGEX.containsMatchIn(cleaned)) return true
            if (STANDALONE_PIN_FIELD_REGEX.containsMatchIn(cleaned)) return true
            // Catch camelCase view IDs like "etOtpCode", "cardNumberInput", "upiPinField"
            val decamel = cleaned.replace(Regex("([a-z])([A-Z])"), "$1 $2")
            if (decamel != cleaned) {
                if (SENSITIVE_TOKEN_REGEX.containsMatchIn(decamel)) return true
                if (STANDALONE_PIN_FIELD_REGEX.containsMatchIn(decamel)) return true
            }
        }
        return false
    }
}
