package dev.leusis.app.core

import java.util.Locale

object SafetyGuardrails {
    private val blockedPrefixes = listOf(
        // Greek banks & fintech
        "gr.nbg.",
        "com.eurobank.",
        "gr.alpha.",
        "com.piraeusbank.",
        "gr.winbank.",
        "com.atticabank.",
        "gr.optima.",
        "com.vivawallet.",
        "com.viva.wallet",
        "gr.snappi.",
        // Global banking, fintech, wallets & crypto
        "com.revolut.",
        "com.paypal.",
        "com.transferwise.",
        "com.wise.",
        "com.n26.",
        "com.monzo.",
        "com.chase.",
        "com.bankofamerica.",
        "com.wf.wellsfargomobile",
        "com.citibank.",
        "com.hsbc.",
        "com.barclays.",
        "com.santander.",
        "com.ing.",
        "com.bunq.",
        "com.klarna.",
        "com.venmo",
        "com.squareup.cash",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa",
        "com.samsung.android.spay",
        "com.coinbase.",
        "com.binance.",
        "com.kraken.",
        "io.metamask",
        "com.wallet.crypto.trustapp",
        // Password managers & 2FA authenticators
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.x8bit.bitwarden",
        "com.onepassword.",
        "com.agilebits.onepassword",
        "com.lastpass.",
        "com.dashlane",
        "keepass2android.",
        "com.kunzisoft.keepass",
        "com.yubico."
    )

    private val blockedSegments = setOf(
        "bank",
        "banking",
        "ebanking",
        "mbanking",
        "authenticator",
        "keepass",
        "bitwarden",
        "1password"
    )

    fun isProtectedPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isEmpty() || pkg == "dev.leusis.app") return false
        if (blockedPrefixes.any { prefix -> pkg == prefix.trimEnd('.') || pkg.startsWith(prefix) }) {
            return true
        }
        return pkg.split('.').any { it in blockedSegments }
    }

    fun blockedErrorMessage(packageName: String): String {
        return "ERROR: BLOCKED_PROTECTED_APP ($packageName is a protected banking/financial/security app. Enable YOLO Mode in Leusis Settings to override.)"
    }

    fun activePhoneCallErrorMessage(): String {
        return "ERROR: ACTIVE_PHONE_CALL (Blocked: an active phone call is in progress on this device. All Leusis actions and calls are blocked until the call ends.)"
    }
}
