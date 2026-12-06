package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class StarFrameAlignmentDeviceTest {
    @get:Rule val timeout = Timeout.seconds(45)

    private val optics = FinderOptics(1000.0, 1000.0, 1280, 960, 0)
    private val place = plannerCities.first()
    private val processor = TestShotProcessor(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun recoversTwoIndependentStarFieldsFromCompressedJpegs() = runBlocking {
        for (fixture in fixtures) {
            val at = Instant.parse(fixture.time)
            val declination = finderDeclination(place, at)
            val raw = finderOrientation(fixture.azimuth + 13.0 - declination, fixture.altitude + 6.0)
            val guide = SkyGuide(place, PlannerTarget.ORION_CONSTELLATION)
            val frame = makeJpeg(fixture.points + listOf(110.0 to 133.0, 1173.0 to 817.0))
            val result = processor.alignStars(frame, StarExposurePose(raw, at), guide)
            assertTrue("${fixture.time}: $result", result is StarFrameAlignmentResult.Aligned)
            val correction = (result as StarFrameAlignmentResult.Aligned).correction
            val (azimuth, altitude) = finderHeading(correction.applyTo(raw), declination)
            val error = skyRay(azimuth, altitude).angleTo(skyRay(fixture.azimuth, fixture.altitude))
            assertTrue("${fixture.time}: $error°", error < 0.3)
        }
    }

    @Test fun rejectsACloudedFrameAndUnexpectedJpegGeometry() = runBlocking {
        val at = Instant.parse(fixtures.first().time)
        val pose = StarExposurePose(finderOrientation(120.0, 30.0), at)
        val blankJpeg = makeJpeg(emptyList())
        val guide = SkyGuide(place, PlannerTarget.ORION_CONSTELLATION)
        assertEquals(StarFrameAlignmentResult.Rejected.TOO_FEW_STARS, processor.alignStars(blankJpeg, pose, guide))
        val rotatedGeometry = blankJpeg.copy(starMetadata = blankJpeg.starMetadata!!.copy(optics = optics.copy(width = 960, height = 1280)))
        assertEquals(StarFrameAlignmentResult.Rejected.CAMERA_DATA_UNAVAILABLE, processor.alignStars(rotatedGeometry, pose, guide))
    }

    private fun makeJpeg(stars: List<Pair<Double, Double>>): TestJpegFrame {
        val pixels = IntArray(optics.width * optics.height) { index ->
            val shade = 13 + (index / optics.width) / 120 + (index % 3)
            Color.rgb(shade, shade, shade)
        }
        stars.forEachIndexed { index, (x, y) ->
            for (row in y.roundToInt() - 4..y.roundToInt() + 4) for (col in x.roundToInt() - 4..x.roundToInt() + 4) {
                val squaredRadius = (x - col) * (x - col) + (y - row) * (y - row)
                val shade = (19 + (190 - index * 3) * exp(-squaredRadius / 1.9)).roundToInt()
                pixels[row * optics.width + col] = Color.rgb(shade, shade, shade)
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, optics.width, optics.height, Bitmap.Config.ARGB_8888)
        val bytes = try {
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
        return TestJpegFrame(bytes, StarJpegMetadata(optics, StarExposureTiming(1, 1, 2, hardwareClockMatches = true)))
    }

    private data class Fixture(val time: String, val azimuth: Double, val altitude: Double, val points: List<Pair<Double, Double>>)

    // Astropy FK5 J2000 -> AltAz, 56.84 N / 60.60 E at sea level, pressure 0.
    // The two skies use HYG positions projected with independent 26° and -33° JPEG rolls.
    private val fixtures = listOf(
        Fixture("2026-12-03T18:00:00Z", 132.0, 33.0, listOf(
            689.72 to 782.14, 518.71 to 495.11, 864.86 to 338.56, 648.73 to 518.09, 654.47 to 114.57,
            596.21 to 650.16, 575.57 to 662.98, 338.11 to 319.76, 538.49 to 806.62, 615.33 to 634.49,
            596.86 to 736.26, 720.89 to 724.68, 1087.19 to 171.96, 412.20 to 213.16,
            72.79 to 446.51, 603.35 to 254.60, 322.49 to 148.51, 803.35 to 510.02
        )),
        Fixture("2026-08-24T19:00:00Z", 244.0, 67.0, listOf(
            775.40 to 559.16, 401.51 to 360.19, 428.96 to 467.53, 897.61 to 327.51, 302.47 to 543.11,
            1102.77 to 57.20, 972.53 to 299.33, 570.47 to 419.73, 555.54 to 729.17, 1142.01 to 814.88,
            1085.82 to 575.15, 165.65 to 565.15, 689.25 to 661.52, 515.44 to 71.85,
            982.86 to 763.94, 1208.80 to 506.13, 400.12 to 866.79, 723.23 to 652.66
        ))
    )
}
