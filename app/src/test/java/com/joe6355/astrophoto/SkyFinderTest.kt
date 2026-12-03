package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test

class SkyFinderTest {
    // Portrait, top edge points up and the rear camera points horizontally to magnetic north.
    private val north = floatArrayOf(1f,0f,0f, 0f,0f,-1f, 0f,1f,0f)

    @Test fun rearCameraUsesTrueNorthAndMagneticDeclinationOnce() {
        assertTrue(projectFinderTarget(15.0, 0.0, 15.0, north, 0).centered)
        val left = projectFinderTarget(0.0, 0.0, 15.0, north, 0)
        assertEquals(15.0, left.distance, 0.0001)
        assertEquals("Левее", left.instruction())
        assertEquals("Правее", projectFinderTarget(10.0, 0.0, 0.0, north, 0).instruction())
        assertEquals("Развернитесь по стрелке", projectFinderTarget(180.0, 0.0, 0.0, north, 0).instruction())
        assertTrue(projectFinderTarget(359.0, 0.0, 0.0, north, 0).centered)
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
