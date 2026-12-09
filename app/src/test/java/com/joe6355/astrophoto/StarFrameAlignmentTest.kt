package com.joe6355.astrophoto

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StarFrameAlignmentTest {
    private val image = listOf(
        -0.34 to 0.23, -0.29 to -0.17, -0.21 to 0.10, -0.13 to -0.28, -0.04 to 0.26,
        0.03 to 0.07, 0.14 to -0.13, 0.17 to 0.32, 0.26 to 0.16, 0.31 to -0.25,
        0.42 to 0.06, 0.28 to -0.01
    ).map { (x, y) -> StarRay(x, y, -1.0).unit() }

    private fun catalogueAt(azimuth: Double, altitude: Double, roll: Double): List<StarRay> {
        val centre = skyRay(azimuth, altitude)
        val east = skyRay(azimuth + 90, 0.0)
        val up = east cross centre
        val angle = Math.toRadians(roll)
        val right = east * cos(angle) + up * sin(angle)
        val top = up * cos(angle) - east * sin(angle)
        return image.map { (right * it.x + top * it.y - centre * it.z).unit() }
    }

    @Test fun recoversTheCentreWithRollSensorErrorAndSpuriousPoints() {
        val sky = catalogueAt(213.0, 56.0, 71.0)
        val clutter = List(130) { index ->
            val random = Random(index)
            skyRay(162 + random.nextDouble() * 94, 15 + random.nextDouble() * 74)
        }
        val noisyImage = image.mapIndexed { index, ray ->
            (ray + StarRay(if (index % 2 == 0) 0.001 else -0.001, 0.0005, 0.0)).unit()
        } + listOf(StarRay(0.28, 0.44, -1.0).unit(), StarRay(0.37, 0.41, -1.0).unit())
        val solution = matchStarFrame(noisyImage, (sky + clutter).shuffled(Random(9)), skyRay(227.0, 50.0))
        assertNotNull(solution)
        assertTrue(solution!!.centre.angleTo(skyRay(213.0, 56.0)) < 0.25)
        assertTrue(solution.matchedStars >= image.size)
        val orientation = finderOrientation(214.0, 50.0)
        val correction = FinderCorrection.fromFrame(orientation, solution.centre, 13.0)!!
        val (az, alt) = finderHeading(correction.applyTo(orientation), 13.0)
        assertEquals(FinderCorrectionSource.FRAME, correction.source)
        assertTrue(skyRay(az, alt).angleTo(skyRay(213.0, 56.0)) < 0.25)
    }

    @Test fun rejectsTooFewStarsAndTwoEquallyPlausibleFields() {
        val expected = skyRay(130.0, 40.0)
        val first = catalogueAt(119.0, 40.0, 35.0)
        val second = catalogueAt(142.0, 40.0, -25.0)
        assertNull(matchStarFrame(image.take(5), first, expected))
        assertNull(matchStarFrame(image, first + second, expected))
        assertNull(matchStarFrame(image, first, skyRay(310.0, 20.0)))
    }

    @Test fun rejectsSparseMatchesEvenWhenTwoSeedStarsGiveAnExactRotation() {
        val centre = skyRay(213.0, 56.0)
        val expected = skyRay(227.0, 50.0)
        val sky = catalogueAt(213.0, 56.0, 71.0)
        val unrelated = skyRay(205.0, 4.0)
        assertNull(matchStarFrame(image, sky.take(6) + unrelated + skyRay(260.0, 3.0), expected))
        assertNull(matchStarFrame(image, sky.take(7) + unrelated, expected))
        val solution = matchStarFrame(image, sky.take(8), expected)
        assertNotNull(solution)
        assertEquals(8, solution!!.matchedStars)
        assertTrue(solution.centre.angleTo(centre) < 0.01)
        val competitor = catalogueAt(240.0, 53.0, -26.0).take(7)
        assertNull(matchStarFrame(image, sky.take(8) + competitor, expected))
    }

    @Test fun horizontalCatalogueAxesAgreeWithTheExistingPlanner() {
        val bytes = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use {
                it.writeInt(1)
                it.writeFloat(18.615639f * 15)
                it.writeFloat(38.783611f)
            }
        }.toByteArray()
        val place = plannerCities.first()
        val now = Instant.parse("2026-08-24T19:00:00Z")
        val vega = targetPosition(PlannerTarget.VEGA, place, now)
        assertTrue(vega.altitude > 0)
        val expected = skyRay(vega.azimuth, vega.altitude)
        val found = StarAlignmentCatalogue.read(bytes.inputStream()).around(place, now, expected, 1.0).single()
        assertTrue(found.angleTo(expected) < 0.001)
    }

    @Test fun exposurePoseIgnoresLaterMotionOnlyWhenClocksCanBeCompared() {
        val epoch = Instant.parse("2026-12-03T18:00:00Z")
        val raw = finderOrientation(120.0, 32.0)
        val moved = finderOrientation(127.0, 29.0)
        val readings = StarExposureSamples(1_000_000_000, epoch)
        for (index in 9L..18L) {
            readings.add(FinderAttitude.Reading(if (index < 17) raw else moved, true, index * 100_000_000))
        }
        val timing = StarExposureTiming(1_100_000_000, 400_000_000, 1_800_000_000, hardwareClockMatches = true)
        assertEquals(epoch.plusMillis(300), readings.pose(timing)?.instant)
        assertNull(readings.pose(timing.copy(hardwareClockMatches = false)))
        assertNull(readings.pose(timing.copy(startElapsedNanos = 1_300_000_000)))
        assertNull(StarExposureSamples(1_000_000_000, epoch).pose(timing))
    }

    @Test fun stableSamplesOnBothSidesOfAShortExposureAreSufficient() {
        val epoch = Instant.parse("2026-12-03T18:00:00Z")
        val samples = StarExposureSamples(1_000_000_000, epoch)
        val rotation = finderOrientation(120.0, 35.0)
        samples.add(FinderAttitude.Reading(rotation, true, 1_000_000_000))
        samples.add(FinderAttitude.Reading(rotation, true, 1_060_000_000))
        val timing = StarExposureTiming(1_018_000_000, 25_000_000, 1_070_000_000, hardwareClockMatches = true)
        assertEquals(epoch.plusMillis(30).plusNanos(500_000), samples.pose(timing)?.instant)
    }
}
