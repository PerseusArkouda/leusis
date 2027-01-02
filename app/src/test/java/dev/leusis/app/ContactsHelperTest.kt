package dev.leusis.app

import dev.leusis.app.core.ContactsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsHelperTest {

    @Test
    fun greekToLatin_handlesAccentsDigraphsAndFinalSigma() {
        assertEquals("giannis papadopoulos", ContactsHelper.greekToLatin("Γιάννης Παπαδόπουλος"))
        assertEquals("giorgos", ContactsHelper.greekToLatin("Γιώργος"))
        assertEquals("lefteris", ContactsHelper.greekToLatin("Λευτέρης"))
        assertEquals("pavlos", ContactsHelper.greekToLatin("Παύλος"))
        assertEquals("christos", ContactsHelper.greekToLatin("Χρήστος"))
        assertEquals("evangelia", ContactsHelper.greekToLatin("Ευαγγελία"))
        assertEquals("psychologos", ContactsHelper.greekToLatin("Ψυχολόγος"))
        assertEquals("alexandros", ContactsHelper.greekToLatin("Αλέξανδρος"))
        assertEquals("bampas", ContactsHelper.greekToLatin("Μπαμπάς"))
        assertEquals("dinos", ContactsHelper.greekToLatin("Ντίνος"))
    }

    @Test
    fun matchesContact_transliteratesGreekAndLatinBidirectionally() {
        assertTrue(ContactsHelper.matchesContact("Γιάννης Παπαδόπουλος", "+306900000000", "Giannis"))
        assertTrue(ContactsHelper.matchesContact("Giannis Papadopoulos", "+306900000000", "Γιάννης"))
        assertTrue(ContactsHelper.matchesContact("Γιάννα", "+306900000000", "gianna"))
        assertTrue(ContactsHelper.matchesContact("Χρήστος", "+306900000000", "Christos"))
        assertTrue(ContactsHelper.matchesContact("Χρήστος", "+306900000000", "Xristos"))
        assertTrue(ContactsHelper.matchesContact("Xristos", "+306900000000", "Χρήστος"))
        assertTrue(ContactsHelper.matchesContact("Σπύρος", "+306900000000", "Spyros"))
        assertTrue(ContactsHelper.matchesContact("Σπύρος", "+306900000000", "Spiros"))
        assertTrue(ContactsHelper.matchesContact("Βαγγέλης", "+306900000000", "Vangelis"))
        assertTrue(ContactsHelper.matchesContact("Βαγγέλης", "+306900000000", "Vaggelis"))
        assertTrue(ContactsHelper.matchesContact("Ειρήνη", "+306900000000", "Irini"))
        assertTrue(ContactsHelper.matchesContact("Ειρήνη", "+306900000000", "Eirini"))
        assertTrue(ContactsHelper.matchesContact("Μπαμπάς", "+306900000000", "Mpampas"))
        assertTrue(ContactsHelper.matchesContact("Μπαμπάς", "+306900000000", "Bampas"))
        assertFalse(ContactsHelper.matchesContact("Μαρία", "+306900000000", "Nikos"))
    }

    @Test
    fun matchesContact_supportsMultiWordTokenMatching() {
        assertTrue(ContactsHelper.matchesContact("Παπαδόπουλος Γιάννης", "+306900000000", "Γιάννης Παπαδόπουλος"))
        assertTrue(ContactsHelper.matchesContact("Παπαδόπουλος Γιάννης", "+306900000000", "Giannis Papadopoulos"))
        assertTrue(ContactsHelper.matchesContact("Γιάννης Κ. Παπαδόπουλος", "+306900000000", "Giannis Papad"))
        assertTrue(ContactsHelper.matchesContact("John - Work (Athens)", "+306900000000", "  John   Athens  "))
        assertFalse(ContactsHelper.matchesContact("Γιάννης Παπαδόπουλος", "+306900000000", "Γιάννης Νίκος"))
        assertFalse(ContactsHelper.matchesContact("John Smith", "+306900000000", "John Doe"))
    }

    @Test
    fun stripPhonePunctuation_andDigitSubstringMatching() {
        assertEquals("306900001234", ContactsHelper.stripPhonePunctuation("+30 (690) 000.1234"))
        assertEquals("2105551234", ContactsHelper.stripPhonePunctuation("\u202A210/555–1234\u202C"))
        assertTrue(ContactsHelper.matchesContact("John Doe", "+30 (690) 000.1234", "+30 690-000"))
        assertTrue(ContactsHelper.matchesContact("John Doe", "+30\u00A0690–000–1234", "690.000/1234"))
        assertTrue(ContactsHelper.matchesContact("John Doe", "210/555-1234", "210555"))
        // Mixed letter + digit query must not falsely match arbitrary phone digits
        assertFalse(ContactsHelper.matchesContact("Alice", "+30 690 200 0000", "Mom 2"))
        assertTrue(ContactsHelper.matchesContact("Mom 2", "+30 690 000 0000", "Mom 2"))
    }

    @Test
    fun clampLimit_andBlankQueries() {
        assertEquals(10, ContactsHelper.clampLimit(null))
        assertEquals(1, ContactsHelper.clampLimit(0))
        assertEquals(1, ContactsHelper.clampLimit(-5))
        assertEquals(30, ContactsHelper.clampLimit(100))
        assertEquals(15, ContactsHelper.clampLimit(15))
        assertTrue(ContactsHelper.matchesContact("John Doe", "+306900000000", "   "))
        assertFalse(ContactsHelper.matchesContact("John Doe", "+306900000000", "---"))
    }
}
