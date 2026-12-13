package com.joe6355.astrophoto

import com.joe6355.astrophoto.processing.jpeg.v2.model.DetectedStar
import com.joe6355.astrophoto.processing.jpeg.v2.registration.PerspectiveRotationGeometry
import io.github.cosinekitty.astronomy.Time
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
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

    @Test fun scalarProjectionsPreserveTheOriginalRayAndBasisArithmetic() {
        val random = Random(901)
        repeat(1000) {
            val p = PhotoPoint(random.nextFloat(), random.nextFloat())
            val f = random.nextDouble(300.0, 4_000.0)
            val x = directions.random(random)
            val second = directions.random(random)
            val y = (second - x * (second dot x)).unit()
            val z = x cross y
            val basis = StarBasis(x, second)
            val ray = StarRay((p.x - 0.5) * width / f, (0.5 - p.y) * height / f, -1.0).unit()
            assertEquals(ray, p.ray(width, height, f))
            assertEquals(StarRay(ray dot x, ray dot y, ray dot z), basis.coordinates(ray))
            assertEquals(x * ray.x + y * ray.y + z * ray.z, basis.direction(ray))
        }
    }

    @Test fun spatialIndexMatchesAnExhaustiveSearchAcrossCellBoundariesAndPoles() {
        val random = Random(82)
        val stars = directions.take(1200) + listOf(StarRay(0.0, 0.0, 1.0), StarRay(0.0, 0.0, -1.0))
        val ordered = stars.indices.sortedBy { stars[it].x }
        val tolerance = 0.28
        val index = NearbyPhotoStars(stars, ordered, tolerance)
        val limit = cos(Math.toRadians(tolerance))
        for (star in stars) {
            val probe = (star + StarRay(random.nextDouble(-0.006, 0.006),
                random.nextDouble(-0.006, 0.006), random.nextDouble(-0.006, 0.006))).unit()
            val nearest = ordered.maxBy { probe dot stars[it] }
            val expected = if ((probe dot stars[nearest]) > limit) nearest else -1
            assertEquals(expected, index.find(probe))
        }
    }

    @Test fun recognisesAPhotoWithoutExifAndLabelsOnlyMeasuredPositions() {
        val centre = skyRay(218.0, 52.0)
        val right = (centre cross StarRay(0.0, 0.0, 1.0)).unit()
        val up = right cross centre
        val focal = PerspectiveRotationGeometry.from35mmEquivalent(width, height, 28.0)!!.focalPixels
        val points = sampleStars(centre, right, up, focal)
        val result = matcher.solve(points, width, height, equivalentFocal = null)
        assertNotNull(result)
        assertTrue(result!!.centre.angleTo(centre) < 0.1)
        assertTrue(result.labels.size >= 25)
        assertTrue(result.labels.all { label -> points.any {
            label.x == (it.x + 0.5f) / width && label.y == (it.y + 0.5f) / height
        } })
    }

    @Test fun projectsMapObjectsIntoARotatedFrameAndExcludesTargetsOutsideIt() {
        val pairs = listOf(PlannerTarget.M82 to PlannerTarget.M38, PlannerTarget.M38 to PlannerTarget.M82)
        val focal = PerspectiveRotationGeometry.from35mmEquivalent(width, height, 28.0)!!.focalPixels
        for ((inside, outside) in pairs) {
            val direction = checkNotNull(inside.photoFixedDirection())
            val east = (direction cross StarRay(0.0, 0.0, 1.0)).unit()
            val centre = (direction + east * 0.15).unit()
            val horizontal = (centre cross StarRay(0.0, 0.0, 1.0)).unit()
            val right = horizontal * cos(0.6) + (horizontal cross centre) * sin(0.6)
            val up = right cross centre
            val expected = project(direction, centre, right, up, focal)
            val points = sampleStars(centre, right, up, focal)

            val solution = checkNotNull(matcher.solve(points, width, height, equivalentFocal = 28.0))
            val actual = solution.objects.single { it.target == inside }.point
            assertEquals(expected.x, actual.x, 0.002f)
            assertEquals(expected.y, actual.y, 0.002f)
            assertTrue(solution.objects.none { it.target == outside })
            assertTrue(solution.objects.all { it.target.isDeepSky })
            if (inside == PlannerTarget.M38) assertTrue(PlannerTarget.CAPELLA in solution.namedStars)
        }
    }

    @Test fun declinesUnrelatedBrightPoints() {
        val random = Random(381)
        val points = List(14) { detection(random.nextFloat() * width, random.nextFloat() * height) }
        assertNull(matcher.solve(points, width, height, equivalentFocal = 28.0))
    }

    @Test fun tracesOnlyMeasuredEdgesOfTheMapBigDipper() {
        val outline = SkyPattern.BIG_DIPPER.outlines
        val starIds = outline.flatMap { it }.distinct()
        val catalogueIds = starIds.associateWith { id ->
            val equatorial = skyMapStarDirection(id).toVector(Time(0.0))
            val reference = StarRay(equatorial.x, equatorial.y, equatorial.z)
            directions.indices.maxBy { directions[it] dot reference }
        }
        val positions = starIds.mapIndexed { index, id -> id to PhotoPoint(index / 8f, (7 - index) / 9f) }.toMap()
        val measured = positions.mapKeys { catalogueIds.getValue(it.key) }
        val expected = outline.flatMap { path ->
            path.zipWithNext { a, b -> PhotoSkyLine(positions.getValue(a), positions.getValue(b)) }
        }

        val full = photoSkyFigures(directions, measured).single()
        assertEquals("Большая Медведица", full.name)
        assertEquals(7, full.lines.size)
        assertEquals(expected, full.lines)

        val omitted = positions.getValue(4660)
        val partial = photoSkyFigures(directions, measured - catalogueIds.getValue(4660)).single()
        assertEquals(expected.filter { it.start != omitted && it.end != omitted }, partial.lines)
        assertTrue(photoSkyFigures(directions, measured.filterKeys {
            it == catalogueIds[4301] || it == catalogueIds[4295]
        }).isEmpty())
    }

    private fun detection(x: Float, y: Float) = DetectedStar(x, y, 100f, 0f, 10f, 2f, 1f, 1f)

    private fun sampleStars(centre: StarRay, right: StarRay, up: StarRay, focal: Double): List<DetectedStar> =
        directions.asSequence().filter { it dot centre > 0.0 }.mapNotNull { ray ->
            val point = project(ray, centre, right, up, focal)
            val x = width * point.x - 0.5f
            val y = height * point.y - 0.5f
            if (x in 5f..width - 6f && y in 5f..height - 6f) detection(x, y) else null
        }.take(35).toList()

    private fun project(ray: StarRay, centre: StarRay, right: StarRay, up: StarRay, focal: Double): PhotoPoint {
        val depth = ray dot centre
        return PhotoPoint((0.5 + focal * (ray dot right) / (width * depth)).toFloat(),
            (0.5 - focal * (ray dot up) / (height * depth)).toFloat())
    }
}
