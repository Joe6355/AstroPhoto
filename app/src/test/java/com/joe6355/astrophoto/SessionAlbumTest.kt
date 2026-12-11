package com.joe6355.astrophoto

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAlbumTest {
    private fun session(folder: String, name: String = folder) =
        SessionSummary(folder, name, "", 0, 0, 0, 0, "")

    @Test fun cameraFolderShowsCaptureTimeEvenAfterImport() {
        val album = session("Session_20260805_035331").copy(createdAtMillis = 1L)
        assertEquals(AlbumHeading("5 августа 2026", "03:53", null), albumHeading(album))
        assertEquals("дорога 10", albumHeading(session("Session_20260813_000543_дорога_10")).name)
        assertEquals("На реке", albumHeading(session("Session_20260813_000543_дорога_10", "На реке")).name)
    }

    @Test fun invalidTimestampDoesNotInventADate() {
        assertEquals("Дата неизвестна", albumHeading(session("Session_20260231_122023")).date)
        assertEquals(AlbumHeading("Дата неизвестна", null, "Альбом"), albumHeading(session("Альбом")))
    }

    @Test fun frameCounterUsesRussianEndings() {
        assertEquals(listOf("0 кадров", "1 кадр", "2 кадра", "10 кадров", "11 кадров", "14 кадров",
            "21 кадр", "24 кадра", "111 кадров"), listOf(0, 1, 2, 10, 11, 14, 21, 24, 111).map(::albumFrameCount))
    }

    @Test fun previewAdaptsToTheViewportAndShortSessions() {
        assertEquals(2, albumPreviewRows(710.dp, 10))
        assertEquals(1, albumPreviewRows(640.dp, 10))
        assertEquals(1, albumPreviewRows(710.dp, 3))
    }

    @Test fun moreTileCountsItsOwnFrameAndOnlyAppearsForOverflow() {
        assertEquals(5, albumRemainingCount(10, 6))
        assertEquals(8, albumRemainingCount(10, 3))
        assertEquals(0, albumRemainingCount(6, 6))
        assertEquals(0, albumRemainingCount(2, 3))
    }

    @Test fun nearBlackJpegNoiseStaysDarkWhileStarsBecomeVisible() {
        val filter = checkNotNull(albumPreviewMatrix(1))
        fun channel(row: Int, r: Int, g: Int, b: Int) = (filter[row] * r + filter[row + 1] * g +
            filter[row + 2] * b + filter[row + 4]).coerceIn(0f, 255f)
        for (row in listOf(0, 5, 10)) {
            assertEquals(0f, channel(row, 4, 0, 6), .01f)
            assertTrue(channel(row, 16, 16, 16) > 150f)
        }
        assertNull(albumPreviewMatrix(90))
    }
}
