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
        val grid = atlas.grid(view, 1.4)
        assertTrue(grid.covers(view, 1.4))
        for (x in -20..20) for (y in -25..25) {
            val p = view.at(x / 40.0, y / 40.0)
            assertEquals(atlas.level(p), grid.level(p))
        }
        val palette = IntArray(8) { 0x40 + it }
        assertEquals(grid.width * grid.height, grid.colors(palette).size)
        assertTrue(grid.colors(IntArray(8) { -1 }).all { it == -1 })
    }

    @Test fun largeViewAndEvictionPreserveTheCentreCell() {
        val city = AtlasPoint(68.97, 33.07)
        val original = atlas.level(city)
        for (lon in -180 until 180 step 10) {
            val view = AtlasView(AtlasPoint(69.0, lon.toDouble()), 640.0)
            val grid = atlas.grid(view, 1.1)
            assertTrue(grid.covers(view, 1.1))
            assertEquals(atlas.level(view.centre), grid.level(view.centre))
        }
        assertEquals(original, atlas.level(city))
    }

    @Test fun panningReusesCellsAndNeverReportsAnOldSelectionOutsideTheWindow() {
        val view = AtlasView(AtlasPoint(54.7, 56.0), 160.0)
        val grid = atlas.grid(view, 1.3)
        assertTrue(grid.width * grid.height < 35_000)
        for (i in -35..35) {
            val moved = view.copy(centre = view.at(i / 100.0, i / 100.0))
            assertTrue(grid.covers(moved, 1.3))
            assertEquals(atlas.level(moved.centre), grid.level(moved.centre))
        }
        assertFalse(grid.covers(view.copy(centre = view.at(.55, 0.0)), 1.3))
        assertNull(grid.level(view.at(1.1, 0.0)))
        assertNull(grid.level(view.at(0.0, -1.5)))
        assertFalse(grid.covers(view.copy(widthKm = 320.0), 1.3))
        assertTrue(grid.covers(view.copy(widthKm = 80.0), 1.3))
    }

    @Test fun pinchAnchorSurvivesPanZoomLatitudeChangesAndLongitudeWrap() {
        val view = AtlasView(AtlasPoint(72.0, -179.9), 160.0)
        val anchor = view.at(-.3, .42)
        val moved = view.transform(-.3, .42, .12, -.18, 1.7)
        assertEquals(-.18, moved.x(anchor.lon), 1e-8)
        assertEquals(.24, moved.y(anchor.lat), 1e-8)
        assertEquals(40.0, moved.transform(.0, .0, .0, .0, 100.0).widthKm, 0.0)
        assertEquals(640.0, moved.transform(.0, .0, .0, .0, .01).widthKm, 0.0)
        for (lat in listOf(90.0, -90.0)) {
            val polar = AtlasView(AtlasPoint(lat, 180.0), 40.0)
            val grid = atlas.grid(polar, 1.2)
            assertTrue(grid.covers(polar, 1.2))
            assertEquals(7, grid.level(polar.centre))
        }
    }

    @Test fun offlineRoadsAndRiversAreProjectedIndependentlyOfLightLevels() {
        val path = "src/main/assets/atlas-landmarks.bin"
        val landmarks = AtlasLandmarks(listOf(File(path), File("app/$path")).first { it.isFile }.inputStream())
        val city = AtlasPoint(54.74, 55.97)
        val grid = atlas.grid(AtlasView(city, 160.0), 1.6)
        val original = grid.level(city)
        val kinds = mutableSetOf<AtlasLandmarks.Kind>()
        landmarks.visit(grid, false) { kind, x0, y0, x1, y1 ->
            kinds += kind
            assertTrue(maxOf(x0, x1) >= 0 && minOf(x0, x1) <= 1)
            assertTrue(maxOf(y0, y1) >= 0 && minOf(y0, y1) <= 1)
            assertTrue(kotlin.math.abs(x0 - x1) * grid.longitudeSpan <= 1.001)
        }
        assertEquals(AtlasLandmarks.Kind.entries.toSet(), kinds)
        landmarks.visit(grid, true) { kind, _, _, _, _ -> assertNotEquals(AtlasLandmarks.Kind.ROAD, kind) }
        assertEquals(original, grid.level(city))
    }

    @Test fun landmarkTilesJoinAtTheDateLineAndNeverBridgeTheWorld() {
        val path = "src/main/assets/atlas-landmarks.bin"
        val landmarks = AtlasLandmarks(listOf(File(path), File("app/$path")).first { it.isFile }.inputStream())
        fun near(lon: Double) = buildList {
            val grid = atlas.grid(AtlasView(AtlasPoint(65.0, lon), 640.0), 1.6)
            landmarks.visit(grid, false) { kind, x0, y0, x1, y1 ->
                assertTrue(kotlin.math.abs(x0 - x1) * grid.longitudeSpan <= 1.001)
                add(listOf(kind.ordinal, (x0 * 10000).toInt(), (y0 * 10000).toInt(), (x1 * 10000).toInt(), (y1 * 10000).toInt()))
            }
        }
        val east = near(180.0)
        assertTrue(east.isNotEmpty())
        assertEquals(east, near(-180.0))
    }

    @Test fun widePolarGridUsesBoundedDisplayMemoryAndFullResolutionSelection() {
        val view = AtlasView(AtlasPoint(87.0, -179.9), 640.0)
        val grid = atlas.grid(view, 2.5)
        assertTrue(grid.width > 3000)
        assertTrue(grid.colors(IntArray(8)).size <= 1024 * 1024)
        for (x in -20..20) {
            val point = view.at(x / 40.0, .28)
            assertEquals(atlas.level(point), grid.level(point))
        }
    }

    @Test fun displaySmoothingLeavesWaterAndMissingDataUnchanged() {
        val levels = ByteArray(9) { 2 }
        levels[0] = 0
        levels[4] = 6
        levels[8] = 7
        val colors = IntArray(8) { 0xff000000.toInt() or (it * 32) }
        val pixels = AtlasGrid(0, 0, 3, 3, levels).colors(colors)
        assertEquals(colors[0], pixels[0])
        assertEquals(colors[7], pixels[8])
        assertTrue(pixels[4] in (colors[2] + 1) until colors[6])
    }
}
