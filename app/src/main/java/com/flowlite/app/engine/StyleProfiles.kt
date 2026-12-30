package com.flowlite.app.engine

import com.flowlite.app.model.StyleProfile

/**
 * Deterministic app-package router for:
 * 1) Automatic banking/payment app detection (security kill-switch)
 * 2) Per-app tone & style selection (Casual / Professional / Developer / Balanced)
 */
object StyleProfiles {

    val DEFAULT_BANKING_PACKAGES: Set<String> = setOf(
        // Global & US/EU banking/wallets
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.chase.sig.android",
        "com.infonow.bofa",
        "com.wf.wellsfargomobile",
        "com.citi.citimobile",
        "com.revolut.revolut",
        "com.monzo.android",
        // India UPI & banking
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        // Password managers
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.dashlane"
    )

    private val CASUAL_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.facebook.orca",
        "com.instagram.android",
        "com.snapchat.android",
        "com.discord",
        "com.google.android.apps.messaging"
    )

    private val PROFESSIONAL_PACKAGES = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.microsoft.teams",
        "com.Slack",
        "com.linkedin.android",
        "com.google.android.apps.docs.editors.docs",
        "notion.id",
        "com.superhuman.mail",
        "com.yahoo.mobile.client.android.mail"
    )

    private val DEVELOPER_PACKAGES = setOf(
        "com.termux",
        "com.github.android",
        "com.foxdebug.acode",
        "com.rhmsoft.code",
        "com.sonelli.juicessh",
        "com.server.auditor.ssh.client"
    )

    fun isBankingOrSensitiveApp(
        packageName: String,
        extraBlocked: Set<String> = emptySet()
    ): Boolean {
        if (packageName.isBlank()) return false
        val lower = packageName.lowercase()
        if (packageName in DEFAULT_BANKING_PACKAGES || packageName in extraBlocked) return true
        // Heuristic fallback for obvious bank/wallet/password package names
        return lower.contains(".bank") ||
            lower.contains("netbanking") ||
            lower.contains("upipay") ||
            lower.contains("bitwarden") ||
            lower.contains("1password") ||
            lower.contains("keepass")
    }

    fun resolveStyle(
        packageName: String,
        overrides: Map<String, StyleProfile>,
        defaultStyle: StyleProfile
    ): StyleProfile {
        overrides[packageName]?.let { return it }
        return when (packageName) {
            in DEVELOPER_PACKAGES -> StyleProfile.DEVELOPER
            in PROFESSIONAL_PACKAGES -> StyleProfile.PROFESSIONAL
            in CASUAL_PACKAGES -> StyleProfile.CASUAL
            else -> defaultStyle
        }
    }
}
