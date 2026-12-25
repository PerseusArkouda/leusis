package dev.leusis.app

import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.SafetyGuardrails
import dev.leusis.app.core.TextUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SafetyGuardrailsTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
    }

    @Test
    fun isProtectedPackage_blocksBanksFintechWalletsAndSecurityApps() {
        val protectedPackages = listOf(
            "gr.nbg.mobilebanking",
            "com.eurobank.mobile",
            "gr.alpha.myalpha",
            "com.piraeusbank.winbank",
            "com.vivawallet.app",
            "com.revolut.revolut",
            "com.paypal.android.p2pmobile",
            "com.google.android.apps.walletnfcrel",
            "com.google.android.apps.authenticator2",
            "com.x8bit.bitwarden",
            "com.onepassword.android",
            "com.example.ebanking.app",
            "org.acme.bank.mobile"
        )
        for (pkg in protectedPackages) {
            assertTrue("Expected blocked: $pkg", SafetyGuardrails.isProtectedPackage(pkg))
        }
    }

    @Test
    fun isProtectedPackage_allowsSafeAppsAndNullOrBlank() {
        val safePackages = listOf(
            "dev.leusis.app",
            "com.android.settings",
            "com.whatsapp",
            "com.spotify.music",
            null,
            ""
        )
        for (pkg in safePackages) {
            assertFalse("Expected allowed: $pkg", SafetyGuardrails.isProtectedPackage(pkg))
        }
    }

    @Test
    fun sensitiveKeywords_includeCallCheckoutAndCoreActions() {
        val samples = listOf("Κλήση", "Call", "Dial", "Αποστολή", "Πληρωμή", "Checkout", "Confirm Order")
        for (label in samples) {
            assertNotNull("Expected sensitive match for '$label'", TextUtils.matchesSensitiveKeyword(label))
        }
        assertEquals(false, LeusisState.yoloMode.value)
    }
}
