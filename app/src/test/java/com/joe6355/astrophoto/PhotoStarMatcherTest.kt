package com.joe6355.astrophoto

import com.joe6355.astrophoto.processing.jpeg.v2.model.DetectedStar
import com.joe6355.astrophoto.processing.jpeg.v2.registration.PerspectiveRotationGeometry
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoStarMatcherTest {
    private val width = 720
    private val height = 960
    private val assets = File("src/main/assets")
    private val directions = StarAlignmentCatalogue.read(File(assets, StarAlignmentCatalogue.ASSET).inputStream()).equatorial
    private val patterns = PhotoStarPatterns.read(File(assets, PhotoStarPatterns.ASSET).inputStream(), directions.size)
    private val matcher = PhotoStarMatcher(directions, patterns, directions.indices.associateWith(Int::toString))

    @Test fun recognisesAPhotoWithoutExifAndLabelsOnlyMeasuredPositions() {
        val centre = skyRay(218.0, 52.0)
        val right = (centre cross StarRay(0.0, 0.0, 1.0)).unit()
        val up = right cross centre
        val focal = PerspectiveRotationGeometry.from35mmEquivalent(width, height, 28.0)!!.focalPixels
        val points = directions.mapNotNull { ray ->
            val depth = ray dot centre
            if (depth <= 0) return@mapNotNull null
            val x = (width * 0.5 - 0.5 + focal * (ray dot right) / depth).toFloat()
            val y = (height * 0.5 - 0.5 - focal * (ray dot up) / depth).toFloat()
            if (x in 5f..width - 6f && y in 5f..height - 6f) detection(x, y) else null
        }.take(35)
        val result = matcher.solve(points, width, height, equivalentFocal = null)
        assertNotNull(result)
        assertTrue(result!!.centre.angleTo(centre) < 0.1)
        assertTrue(result.labels.size >= 25)
        assertTrue(result.labels.all { label -> points.any {
            label.x == (it.x + 0.5f) / width && label.y == (it.y + 0.5f) / height
        } })
    }

    @Test fun declinesUnrelatedBrightPoints() {
        val random = Random(381)
        val points = List(14) { detection(random.nextFloat() * width, random.nextFloat() * height) }
        assertNull(matcher.solve(points, width, height, equivalentFocal = 28.0))
    }

    private fun detection(x: Float, y: Float) = DetectedStar(x, y, 100f, 0f, 10f, 2f, 1f, 1f)
}
