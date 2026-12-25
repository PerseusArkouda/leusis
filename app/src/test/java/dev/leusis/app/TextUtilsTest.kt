package dev.leusis.app

import dev.leusis.app.core.TextUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TextUtilsTest {

    @Test
    fun stripAccents_handlesGreekAndLatin() {
        assertEquals("γιαννα", TextUtils.stripAccents("Γιάννα"))
        assertEquals("αποστολη", TextUtils.stripAccents("Αποστολή"))
        assertEquals("cafe resume", TextUtils.stripAccents("Café Résumé"))
    }

    @Test
    fun matchesSensitiveKeyword_matchesGreekWithoutAccents() {
        assertEquals("αποστολή", TextUtils.matchesSensitiveKeyword("αποστολη μηνυματος"))
        assertEquals("πληρωμή", TextUtils.matchesSensitiveKeyword("Επιβεβαίωση πληρωμης?".replace("πληρωμης", "πληρωμη")))
        assertEquals("διαγραφή", TextUtils.matchesSensitiveKeyword("ΔΙΑΓΡΑΦΗ"))
    }

    @Test
    fun matchesSensitiveKeyword_avoidsSubstringFalsePositives() {
        assertNull(TextUtils.matchesSensitiveKeyword("sender profile"))
        assertNull(TextUtils.matchesSensitiveKeyword("resend code"))
        assertNull(TextUtils.matchesSensitiveKeyword("payment"))
        assertNull(TextUtils.matchesSensitiveKeyword("display settings"))
        assertNotNull(TextUtils.matchesSensitiveKeyword("Send message"))
        assertNotNull(TextUtils.matchesSensitiveKeyword("Pay now!"))
    }
}
