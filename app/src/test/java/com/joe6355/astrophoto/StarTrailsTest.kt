package com.joe6355.astrophoto

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class StarTrailsTest {
    @Test fun tilesKeepAllObservedStarPositionsAndDoNotSumTheSky() {
        val sky = 0xff030507.toInt()
        val out = IntArray(5 * 4) { sky }
        val first = intArrayOf(0xffe04188.toInt(), sky, sky, sky, sky, sky)
        val second = intArrayOf(0xff509173.toInt(), sky, sky, sky, sky, 0xffaabbcc.toInt())
        for (frame in listOf(first, second, first)) {
            lightenTrailTile(out, 5, 1, 1, 3, 2, frame)
        }
        assertEquals(0xffe09188.toInt(), out[6])
        assertEquals(0xffaabbcc.toInt(), out[13])
        assertEquals(out.size - 2, out.count { it == sky })
    }

    @Test fun separateTilesAndOrderProduceTheSameImage() {
        val a = intArrayOf(0x10a010, 0xaaa, 0xffffff, 0x12, 0x32, 0x50)
        val b = intArrayOf(0x018881, 0x6677, 0x1234, 0xf1, 0x9876, 0x21)
        val all = IntArray(6)
        val tiles = IntArray(6)
        for (frame in listOf(a, b)) lightenTrailTile(all, 3, 0, 0, 3, 2, frame)
        for (frame in listOf(b, a)) {
            for (row in 0..1) lightenTrailTile(tiles, 3, 0, row, 3, 1, frame.copyOfRange(row * 3, row * 3 + 3))
        }
        assertArrayEquals(all, tiles)
    }

    @Test fun namedPngIsDiscoverableWithoutOverwritingAnotherResult() {
        val base = buildProcessedResultBaseName(ProcessedOutputType.STAR_TRAILS, 0, ZoneOffset.UTC)
            .substringBeforeLast('.') + ".png"
        assertEquals("StarTrails_19700101_000000.png", base)
        val saved = findUniqueProcessedResultName(base) { it == base }
        assertEquals("StarTrails_19700101_000000_01.png", saved)
        assertEquals(ProcessedResultType.STAR_TRAILS, processedResultTypeForFileName(saved))
        assertEquals("image/png", processedImageMimeType(saved))
    }
}
