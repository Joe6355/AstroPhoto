package com.joe6355.astrophoto

import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PhotoObjectDetailsTest {
    private val assets = File("src/main/assets")
    private val details = File(assets, STAR_DETAILS_ASSET).readBytes()
    private val rays = StarAlignmentCatalogue.read(File(assets, StarAlignmentCatalogue.ASSET).inputStream()).equatorial

    @Test fun allLabelledStarsAndDeepSkyTargetsHaveCards() {
        assertEquals(8 + rays.size * 10, details.size)
        val labels = File(assets, "photo-star-names.tsv").readLines().associate {
            it.substringBefore('\t').toInt() to it.substringAfter('\t')
        }
        var previous = Double.NEGATIVE_INFINITY
        val constellations = mutableSetOf<String>()
        for (index in rays.indices) {
            val star = readStarDetails(ByteArrayInputStream(details), index)
            constellations += star.constellation
            val magnitude = star.magnitude.replace(',', '.').toDouble()
            assertTrue(magnitude >= previous)
            previous = magnitude
            assertTrue(star.lightYears == null || star.lightYears in 0.1..326200.0)
        }
        assertEquals(88, constellations.size)
        assertTrue(labels.keys.all { it in rays.indices })
        val mizar = readStarDetails(ByteArrayInputStream(details), labels.entries.single { it.value == "Мицар" }.key)
        assertEquals("Большая Медведица", mizar.constellation)
        assertEquals(85.8, mizar.lightYears!!, 0.1)
        assertEquals("2,23", mizar.magnitude)
        assertEquals(PlannerTarget.entries.filter { it.isDeepSky }.toSet(), deepSkyDetails.keys)
        assertEquals("Возничий", deepSkyDetails.getValue(PlannerTarget.M38).constellation)
        assertEquals("≈ 12 млн св. лет", deepSkyDetails.getValue(PlannerTarget.M82).distanceText)
    }

    @Test fun unreliableParallaxIsNotPresentedAsARealDistance() {
        val noParallax = details.copyOf().apply { fill(0, 8, 12) }
        val star = readStarDetails(ByteArrayInputStream(noParallax), 0)
        assertNull(star.lightYears)
        assertEquals("Нет оценки", star.distanceText)
    }

    @Test fun cataloguePinFollowsMapProjectionEvenBelowTheHorizon() {
        val place = plannerCities.first()
        val star = PhotoStarLabel(.5f, .5f, "Сириус", 0, rays.first(), null)
        val heights = (0..23).map { hour ->
            val now = Instant.parse("2026-12-13T00:00:00Z").plusSeconds(hour * 3600L)
            val actual = star.positionAt(place, now)
            val expected = targetPosition(PlannerTarget.SIRIUS, place, now)
            assertEquals(expected.altitude, actual.altitude, 0.04)
            assertEquals(expected.azimuth, actual.azimuth, 0.1)
            val rotation = finderOrientation(actual.azimuth, actual.altitude)
            val point = projectFinderTarget(actual.azimuth, actual.altitude, 0.0, rotation, 0)
            assertTrue(skyMapOffset(point, 10f)!!.getDistance() < 1f)
            actual.altitude
        }
        assertTrue(heights.min() < 0 && heights.max() > 0)
    }
}
