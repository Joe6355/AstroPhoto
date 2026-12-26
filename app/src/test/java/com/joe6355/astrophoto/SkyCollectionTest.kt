package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test

class SkyCollectionTest {
    private val sirius = PlannerTarget.SIRIUS
    private val galaxy = PlannerTarget.M82

    private fun frame(folder: String, confirmed: Boolean = false): CollectionFrame {
        val photo = ImageSourceReference("001.jpg", "Pictures/AstroPhoto/$folder/Lights/", null, null)
        val entry = PhotoFigureEntry(photo, setOf("Большая Медведица"),
            setOf(galaxy, sirius, PlannerTarget.BIG_DIPPER, PlannerTarget.MOON),
            listOf(0, 0, 1, 1, -1, 5000), if (confirmed) setOf(galaxy) else emptySet())
        return CollectionFrame(entry, PhotoJournalMatch(photo, folder))
    }

    @Test fun objectAndFrameCountsDeduplicateMatchesAndSeparateSessions() {
        val original = frame("one")
        val verified = frame("two", true)
        val objects = collectObjects(listOf(original, original, verified),
            mapOf(0 to "Sirius", 1 to "HIP 123"), listOf(sirius.photoFixedDirection()!!, StarRay(0.0, 0.0, -1.0)))
        assertEquals(4, objects.size)
        assertEquals(2, objects.single { it.target == sirius }.count)
        assertEquals(2, objects.single { it.label == "HIP 123" }.count)
        val figure = objects.single { it.label == "Большая Медведица" }
        assertEquals(JournalCategory.FIGURES, figure.type)
        assertEquals(2, figure.count)
        val galaxyEntry = objects.single { it.target == galaxy }
        assertEquals(JournalCategory.GALAXIES, galaxyEntry.type)
        assertEquals(2, galaxyEntry.frames.size)
        assertEquals(1, galaxyEntry.count)
        assertTrue(galaxyEntry.confirmed(verified))
        assertFalse(galaxyEntry.confirmed(original))
    }

    @Test fun oldJournalEntriesAndUnconfirmedProjections() {
        val raw = frame("old")
        val projected = raw.copy(entry = PhotoFigureEntry(raw.entry.photo,
            setOf("Большая Медведица"), setOf(PlannerTarget.ANDROMEDA)))
        val objects = collectObjects(listOf(projected), emptyMap(), emptyList())
        assertEquals(1, objects.count { it.count > 0 })
        assertEquals(0, objects.single { it.target == PlannerTarget.ANDROMEDA }.count)
        assertEquals(PlannerTarget.BIG_DIPPER, objects.first().target)
    }

    @Test fun normalizesMessierQueriesButRetainsCyrillicWords() {
        assertEquals("m38", journalSearchTerm(" М 38 "))
        assertEquals("m82", journalSearchTerm("M82"))
        assertEquals("медведица", journalSearchTerm("Медведица"))
        assertTrue(PlannerTarget.ANDROMEDA.matchesJournalTerm(journalSearchTerm("М 31")))
        assertTrue(PlannerTarget.PLEIADES.matchesJournalTerm("m45"))
        assertTrue(PlannerTarget.ORION.matchesJournalTerm("m42"))
        assertTrue(PlannerTarget.BIG_DIPPER.matchesJournalTerm("Медведица"))
        assertFalse(PlannerTarget.M82.matchesJournalTerm("m31"))
    }
}
