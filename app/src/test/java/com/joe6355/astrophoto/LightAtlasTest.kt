package com.joe6355.astrophoto

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LightAtlasTest {
    private val atlas by lazy {
        val path = "src/main/assets/night-lights.bin"
        LightAtlas(listOf(File(path), File("app/$path")).first { it.isFile }.inputStream())
    }

    @Test fun packedAtlasSeparatesCityLightsWaterAndMissingData() {
        assertEquals(6, atlas.level(AtlasPoint(55.75, 37.62)))
        assertTrue(atlas.level(AtlasPoint(68.97, 33.07)) in 4..6)
        assertEquals(0, atlas.level(AtlasPoint(0.0, 0.0)))
        assertEquals(7, atlas.level(AtlasPoint(88.0, 37.62)))
        assertEquals(7, atlas.level(AtlasPoint(-80.0, 20.0)))
        assertNull(atlas.darkerNear(AtlasPoint(88.0, 0.0)))
        assertNull(atlas.darkerNear(AtlasPoint(0.0, 0.0)))
    }

    @Test fun searchReturnsDarkerLandWithinTheAdvertisedDistance() {
        val city = AtlasPoint(56.84, 60.60)
        val darker = checkNotNull(atlas.darkerNear(city))
        assertTrue(atlas.level(darker) in 1 until atlas.level(city))
        assertTrue(city.distanceTo(darker) in 5.0..80.0)
        for (x in -1..1) for (y in -1..1) {
            assertTrue(atlas.level(AtlasPoint(darker.lat + y / 40.0, darker.lon + x / 40.0)) in 1 until atlas.level(city))
        }
    }

    @Test fun viewWrapsAcrossTheDateLineAndRendersAccordingToTheSelectedPalette() {
        val view = AtlasView(AtlasPoint(60.0, 179.99), 180.0)
        val across = view.at(.25, -.1)
        assertTrue(across.lon < 0)
        assertEquals(.25, view.x(across.lon), 1e-8)
        assertEquals(-.1, view.y(across.lat), 1e-8)
        assertTrue(view.centre.distanceTo(across) in 47.0..50.0)
        assertEquals(atlas.level(AtlasPoint(60.0, 180.0)), atlas.level(AtlasPoint(60.0, -180.0)))
        val palette = IntArray(8) { 0x40 + it }
        val pixels = atlas.render(view, 11, 9, palette)
        assertEquals(99, pixels.size)
        assertEquals(palette[atlas.level(view.centre)], pixels[49])
        assertTrue(pixels.all { it in palette })
    }

    @Test fun largeViewAndEvictionPreserveTheCentreCell() {
        val city = AtlasPoint(68.97, 33.07)
        val original = atlas.level(city)
        val palette = IntArray(8) { it }
        for (lon in -180 until 180 step 10) {
            val pixels = atlas.render(AtlasView(AtlasPoint(69.0, lon.toDouble()), 640.0), 67, 55, palette)
            assertTrue(pixels.all { it in 0..7 })
        }
        assertEquals(original, atlas.level(city))
    }
}
