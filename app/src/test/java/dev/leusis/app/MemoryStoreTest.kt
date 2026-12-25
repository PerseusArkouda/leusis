package dev.leusis.app

import dev.leusis.app.core.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MemoryStoreTest {

    @Before
    fun setUp() {
        MemoryStore.resetForTest()
    }

    @Test
    fun saveAndDeduplicate_byNormalizedTitleAndPackage() {
        val first = MemoryStore.save(
            context = null,
            title = "Άνοιγμα Μπαταρίας",
            steps = listOf("launch_app com.android.settings", "tap Μπαταρία"),
            packageName = "com.android.settings",
            tags = listOf("battery", "μπαταρία"),
            quirks = "Opens com.miui.securitycenter"
        )
        assertEquals(1, first.successCount)
        assertEquals(1, MemoryStore.playbooks.value.size)

        val updated = MemoryStore.save(
            context = null,
            title = "ανοιγμα μπαταριας",
            steps = listOf("launch_app com.android.settings", "scroll down", "tap Μπαταρία"),
            packageName = "com.android.settings"
        )
        assertEquals(first.id, updated.id)
        assertEquals(2, updated.successCount)
        assertEquals(3, updated.steps.size)
        assertEquals("Opens com.miui.securitycenter", updated.quirks)
        assertEquals(1, MemoryStore.playbooks.value.size)
    }

    @Test
    fun search_isAccentInsensitiveAndRanksByPackageAndReliability() {
        val settingsGood = MemoryStore.save(
            context = null,
            title = "Άνοιγμα Μπαταρίας",
            steps = listOf("tap Μπαταρία"),
            packageName = "com.android.settings",
            tags = listOf("μπαταρία")
        )
        MemoryStore.rate(null, settingsGood.id, success = true)
        MemoryStore.rate(null, settingsGood.id, success = true)

        val other = MemoryStore.save(
            context = null,
            title = "Μπαταρία widget",
            steps = listOf("add widget"),
            packageName = "com.example.widgets",
            tags = listOf("battery")
        )
        MemoryStore.rate(null, other.id, success = false)
        MemoryStore.rate(null, other.id, success = false)

        val matches = MemoryStore.search(query = "μπαταρια", packageName = "com.android.settings")
        assertEquals(1, matches.size)
        assertEquals(settingsGood.id, matches.first().id)

        val allMatches = MemoryStore.search(query = "μπαταρια")
        assertEquals(2, allMatches.size)
        assertEquals(settingsGood.id, allMatches.first().id)
    }

    @Test
    fun formatForMcp_flagsStaleAppVersion() {
        val pb = MemoryStore.save(
            context = null,
            title = "Share photo",
            steps = listOf("tap Share"),
            packageName = "com.example.photos"
        )
        val withVersion = pb.copy(appVersion = "1.0.0")
        val formatted = MemoryStore.formatForMcp(listOf(withVersion)) { "2.1.0" }
        assertTrue(formatted.contains("[STALE: app updated 1.0.0 -> 2.1.0]"))
    }

    @Test
    fun rateAndExportImport_roundTripsCleanly() {
        val pb = MemoryStore.save(
            context = null,
            title = "Toggle VPN",
            steps = listOf("open quick settings", "tap VPN"),
            packageName = "com.android.systemui"
        )
        val rated = MemoryStore.rate(null, pb.id, success = false, note = "Moved to page 2")
        assertNotNull(rated)
        assertEquals(1, rated!!.failCount)
        assertTrue(rated.quirks.contains("Moved to page 2"))

        val exported = MemoryStore.exportJson()
        MemoryStore.clearAll(null)
        assertTrue(MemoryStore.playbooks.value.isEmpty())

        val importRes = MemoryStore.importJson(null, exported)
        assertTrue(importRes.isSuccess)
        assertEquals(1, importRes.getOrNull())
        assertEquals("Toggle VPN", MemoryStore.playbooks.value.first().title)

        assertTrue(MemoryStore.delete(null, pb.id))
        assertFalse(MemoryStore.delete(null, pb.id))
    }
}
