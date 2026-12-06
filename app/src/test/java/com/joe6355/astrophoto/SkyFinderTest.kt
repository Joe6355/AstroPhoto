package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test

class SkyFinderTest {
    // Portrait, top edge points up and the rear camera points horizontally to magnetic north.
    private val north = floatArrayOf(1f,0f,0f, 0f,0f,-1f, 0f,1f,0f)

    @Test fun cameraMarkerMatchesStreamCropViewportAndDisplayRotation() {
        // 8 x 6 mm sensor, 4 mm lens, 16:9 stream crops its height to 4.5 mm.
        val lens = finderOptics(4.0, 8.0, 6.0, 1600, 900, 1)!!
        assertEquals(800.0, lens.fx, 1e-8)
        assertEquals(800.0, lens.fy, 1e-8)
        val right = projectFinderTarget(45.0, 0.0, 0.0, north, 0)
        assertEquals(800f, lens.offset(right, 900f, 1600f, 0)!!.first, .01f)
        assertEquals(1600f, lens.offset(right, 1800f, 1600f, 0)!!.first, .01f)
        assertEquals(-800f, lens.offset(projectFinderTarget(45.0, 0.0, 0.0, north, 1), 1600f, 900f, 1)!!.second, .01f)
        assertEquals(0f, lens.offset(projectFinderTarget(0.0, 0.0, 0.0, north, 0), 900f, 1600f, 0)!!.first, .01f)
        assertNull(lens.offset(projectFinderTarget(180.0, 0.0, 0.0, north, 0), 900f, 1600f, 0))
        assertNull(finderOptics(0.0, 8.0, 6.0, 1600, 900, 1))
    }

    @Test fun rearCameraUsesTrueNorthAndMagneticDeclinationOnce() {
        assertTrue(projectFinderTarget(15.0, 0.0, 15.0, north, 0).centered)
        val left = projectFinderTarget(0.0, 0.0, 15.0, north, 0)
        assertEquals(15.0, left.distance, 0.0001)
        assertEquals("Левее", left.instruction())
        assertEquals("Правее", projectFinderTarget(10.0, 0.0, 0.0, north, 0).instruction())
        assertEquals("Развернитесь по стрелке", projectFinderTarget(180.0, 0.0, 0.0, north, 0).instruction())
        assertTrue(projectFinderTarget(359.0, 0.0, 0.0, north, 0).centered)
    }

    @Test fun manualSkyMapKeepsNorthAndAltitudeInScreenCoordinates() {
        val heading = finderOrientation(359.0, 45.0)
        assertTrue(projectFinderTarget(359.0, 45.0, 0.0, heading, 0).centered)
        assertEquals("Выше", projectFinderTarget(359.0, 65.0, 0.0, heading, 0).instruction())
        assertEquals("Правее", projectFinderTarget(13.0, 45.0, 0.0, heading, 0).instruction())
    }

    @Test fun moonCorrectionUsesWorldOrientationAndRejectsATargetBehindCamera() {
        val pose = finderOrientation(21.0, 37.0)
        val moon = FinderCorrection.fromMoon(pose, 43.0, 43.0, 9.0)!!
        val corrected = moon.applyTo(pose)
        assertEquals(0.0, projectFinderTarget(43.0, 43.0, 9.0, corrected, 0).distance, .05)
        assertEquals(0.0, projectFinderTarget(43.0, 43.0, 9.0, corrected, 1).distance, .05)
        val moved = moon.applyTo(finderOrientation(21.0, 22.0))
        assertEquals(15.0, projectFinderTarget(43.0, 43.0, 9.0, moved, 0).distance, .05)
        assertNull(FinderCorrection.fromMoon(pose, 214.0, 0.0, 9.0))
    }

    @Test fun correctedCameraAndMapShareTheCentreAndDirectionAcrossScreenRotations() {
        val rawRotation = finderOrientation(345.0, 34.0)
        val correction = FinderCorrection.fromMoon(rawRotation, 8.0, 40.0, 12.0)!!
        val reading = FinderAttitude.Reading(rawRotation, reliable = false)
        assertNull(reading.guideRotation(null))
        val rotation = reading.guideRotation(correction)!!
        val (heading, altitude) = finderHeading(rotation, 12.0)
        assertEquals(8.0, heading, .01)
        assertEquals(40.0, altitude, .01)
        val manual = finderOrientation(heading, altitude)
        assertTrue(projectFinderTarget(8.0, 40.0, 0.0, manual, 0).centered)
        val lens = finderOptics(4.0, 8.0, 6.0, 1600, 900, 1)!!
        for (turn in 0..3) {
            val centre = projectFinderTarget(8.0, 40.0, 12.0, rotation, turn)
            val mapCentre = skyMapOffset(centre, 10f)!!
            val cameraCentre = lens.offset(centre, 900f, 1600f, turn)!!
            assertEquals(0f, mapCentre.getDistance(), .1f)
            assertEquals(0f, cameraCentre.first, .1f)
            assertEquals(0f, cameraCentre.second, .1f)
            val offCentre = projectFinderTarget(15.0, 48.0, 12.0, rotation, turn)
            val map = skyMapOffset(offCentre, 10f)!!
            val camera = lens.offset(offCentre, 900f, 1600f, turn)!!
            assertTrue(map.x * camera.first > 0)
            assertTrue(map.y * camera.second > 0)
        }
    }

    @Test fun screenRotationsPreserveTheTargetAndRotateItsArrow() {
        val hints = listOf("Выше", "Левее", "Ниже", "Правее")
        for (quarter in hints.indices) {
            val at = projectFinderTarget(0.0, 30.0, 0.0, north, quarter)
            assertEquals(30.0, at.distance, 0.0001)
            assertEquals(hints[quarter], at.instruction())
        }
        val lookingEast = floatArrayOf(0f,0f,-1f, -1f,0f,0f, 0f,1f,0f)
        assertTrue(projectFinderTarget(90.0, 0.0, 0.0, lookingEast, 0).centered)
        assertEquals("Правее и выше", projectFinderTarget(25.0, 25.0, 0.0, north, 0).instruction())
    }

    @Test fun missingCompassStillProvidesVerbalDirectionAndHorizon() {
        assertTrue(skyDirectionWords(87.0, 27.0).startsWith("Смотрите на восток"))
        assertTrue(skyDirectionWords(315.0, 10.0).contains("северо-запад"))
        assertEquals("Сейчас под горизонтом", skyDirectionWords(15.0, -2.0))
        assertEquals("Почти над головой", skyDirectionWords(190.0, 88.0))
    }
}
