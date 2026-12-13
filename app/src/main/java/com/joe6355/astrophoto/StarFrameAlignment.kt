package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.rotationEqjHor
import java.io.DataInputStream
import java.io.InputStream
import java.time.Instant
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Directions use east, north and up on the sky, or right, up and back in a rear JPEG.
internal data class StarRay(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: StarRay) = StarRay(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: StarRay) = StarRay(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Double) = StarRay(x * scale, y * scale, z * scale)
    infix fun dot(other: StarRay) = x * other.x + y * other.y + z * other.z
    infix fun cross(other: StarRay) = StarRay(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x)
    fun unit() = this * (1.0 / sqrt(this dot this))
    fun angleTo(other: StarRay) = Math.toDegrees(acos((this dot other).coerceIn(-1.0, 1.0)))
    fun azimuth() = Math.toDegrees(atan2(x, y)).mod(360.0)
    fun altitude() = Math.toDegrees(asin(z.coerceIn(-1.0, 1.0)))
}

internal fun skyRay(azimuth: Double, altitude: Double): StarRay {
    val az = Math.toRadians(azimuth)
    val alt = Math.toRadians(altitude)
    return StarRay(cos(alt) * sin(az), cos(alt) * cos(az), sin(alt))
}

internal class StarAlignmentCatalogue private constructor(internal val equatorial: List<StarRay>) {
    fun around(place: PlannerPlace, instant: Instant, centre: StarRay, radiusDegrees: Double): List<StarRay> {
        val time = Time.fromMillisecondsSince1970(instant.toEpochMilli())
        val rotation = rotationEqjHor(time, place.observer)
        val limit = cos(Math.toRadians(radiusDegrees))
        return equatorial.asSequence().map { ray ->
            val horizontal = rotation.rotate(Vector(ray.x, ray.y, ray.z, time))
            StarRay(-horizontal.y, horizontal.x, horizontal.z)
        }.filter { it.z >= 0 && (it dot centre) >= limit }.take(MAX_REFERENCE_STARS).toList()
    }

    companion object {
        private const val MAX_REFERENCE_STARS = 192
        const val ASSET = "star-alignment-catalog.bin"

        fun read(input: InputStream): StarAlignmentCatalogue = DataInputStream(input.buffered()).use { data ->
            val count = data.readInt()
            require(count in 1..50_000)
            val directions = List(count) {
                val ra = Math.toRadians(data.readFloat().toDouble())
                val dec = Math.toRadians(data.readFloat().toDouble())
                StarRay(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
            }
            require(data.read() == -1)
            StarAlignmentCatalogue(directions)
        }
    }
}

internal fun FinderOptics.rayAt(x: Double, y: Double, imageWidth: Int, imageHeight: Int): StarRay = StarRay(
    ((x + 0.5) / imageWidth - 0.5) * width / fx,
    (0.5 - (y + 0.5) / imageHeight) * height / fy,
    -1.0
).unit()

internal data class StarFrameSolution(val centre: StarRay, val matchedStars: Int, val rmsDegrees: Double)

private val jpegCentre = StarRay(0.0, 0.0, -1.0)
internal const val STAR_ALIGNMENT_MIN_MATCHES = 8
private const val solutionMatchMargin = 2
private const val competingSolutionMinMatches = STAR_ALIGNMENT_MIN_MATCHES - solutionMatchMargin
internal const val STAR_ALIGNMENT_SEARCH_DEGREES = 35.0
private const val pairToleranceDegrees = 0.65
private val pointToleranceRadians = Math.toRadians(0.6)
private val pointTolerance = cos(pointToleranceRadians)
private val pointChord = 2 * sin(pointToleranceRadians / 2)
private val sameCentre = cos(Math.toRadians(1.2))

internal class StarBasis(first: StarRay, second: StarRay) {
    private val x = first
    private val y = (second - x * (second dot x)).unit()
    private val z = x cross y

    fun coordinates(ray: StarRay) = coordinates(ray.x, ray.y, ray.z, ::StarRay)
    fun direction(coordinates: StarRay) = direction(coordinates.x, coordinates.y, coordinates.z, ::StarRay)

    // Scalar overloads avoid allocating temporary rays for every rejected plate.
    inline fun <T> coordinates(a: Double, b: Double, c: Double, result: (Double, Double, Double) -> T) = result(
        a * x.x + b * x.y + c * x.z,
        a * y.x + b * y.y + c * y.z,
        a * z.x + b * z.y + c * z.z
    )

    inline fun <T> direction(a: Double, b: Double, c: Double, result: (Double, Double, Double) -> T) = result(
        x.x * a + y.x * b + z.x * c,
        x.y * a + y.y * b + z.y * c,
        x.z * a + y.z * b + z.z * c
    )
}

private data class StarPair(val first: Int, val second: Int, val separation: Double)

/** Two stars propose a rotation. The rest of the image must independently support it. */
internal fun matchStarFrame(observed: List<StarRay>, catalogue: List<StarRay>, expectedCentre: StarRay,
                            checkCancelled: () -> Unit = {}): StarFrameSolution? {
    val image = observed.take(24)
    if (image.size < STAR_ALIGNMENT_MIN_MATCHES || catalogue.size < STAR_ALIGNMENT_MIN_MATCHES) return null
    val cataloguePairs = buildList {
        for (first in catalogue.indices) for (second in first + 1 until catalogue.size) {
            val separation = catalogue[first].angleTo(catalogue[second])
            if (separation in 5.0..100.0) add(StarPair(first, second, separation))
        }
    }.sortedBy { it.separation }
    val catalogueByX = catalogue.sortedBy { it.x }
    val solutions = mutableListOf<StarFrameSolution>()
    val centreLimit = cos(Math.toRadians(STAR_ALIGNMENT_SEARCH_DEGREES))

    val seeds = image.take(12)
    for (first in seeds.indices) for (second in first + 1 until seeds.size) {
        checkCancelled()
        val separation = seeds[first].angleTo(seeds[second])
        if (separation < 6.0) continue
        val cameraBasis = StarBasis(seeds[first], seeds[second])
        val localImage = image.map(cameraBasis::coordinates)
        val localCentre = cameraBasis.coordinates(jpegCentre)
        val minSeparation = separation - pairToleranceDegrees
        val maxSeparation = separation + pairToleranceDegrees
        val start = cataloguePairs.binarySearchBy(minSeparation) { it.separation }.let { if (it >= 0) it else -it - 1 }
        for (index in start until cataloguePairs.size) {
            val pair = cataloguePairs[index]
            if (pair.separation > maxSeparation) break
            for (order in 0..1) {
                val skyBasis = if (order == 1) StarBasis(catalogue[pair.second], catalogue[pair.first])
                    else StarBasis(catalogue[pair.first], catalogue[pair.second])
                val centre = skyBasis.direction(localCentre).unit()
                if ((centre dot expectedCentre) < centreLimit) continue
                val score = verifyStarRotation(skyBasis, localImage, image, catalogueByX, centre) ?: continue
                val same = solutions.indexOfFirst { (it.centre dot centre) >= sameCentre }
                if (same < 0) solutions += score
                else if (solutionOrder.compare(score, solutions[same]) < 0) solutions[same] = score
            }
        }
    }
    val ranked = solutions.sortedWith(solutionOrder)
    val best = ranked.firstOrNull() ?: return null
    if (best.matchedStars < STAR_ALIGNMENT_MIN_MATCHES) return null
    if (ranked.getOrNull(1)?.let { best.matchedStars - it.matchedStars < solutionMatchMargin } == true) return null
    return best
}

private val solutionOrder = compareByDescending<StarFrameSolution> { it.matchedStars }.thenBy { it.rmsDegrees }

private fun verifyStarRotation(skyBasis: StarBasis, localImage: List<StarRay>, image: List<StarRay>,
                               catalogueByX: List<StarRay>, centre: StarRay): StarFrameSolution? {
    val used = IntArray(image.size)
    var hits = 0
    var errorSquared = 0.0
    var minX = Double.POSITIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    for (i in localImage.indices) {
        if (hits + localImage.size - i < competingSolutionMinMatches) return null
        val direction = skyBasis.direction(localImage[i])
        var nearest = -1
        var similarity = pointTolerance
        // A coordinate difference greater than the chord excludes a match within the angular tolerance.
        val start = catalogueByX.binarySearchBy(direction.x - pointChord) { it.x }.let { if (it >= 0) it else -it - 1 }
        val lastX = direction.x + pointChord
        for (j in start until catalogueByX.size) {
            val reference = catalogueByX[j]
            if (reference.x > lastX) break
            val dot = direction dot reference
            if (dot > similarity) {
                nearest = j
                similarity = dot
            }
        }
        if (nearest < 0 || (0 until hits).any { used[it] == nearest }) continue
        used[hits++] = nearest
        val distance = Math.toDegrees(acos(similarity.coerceAtMost(1.0)))
        errorSquared += distance * distance
        minX = minOf(minX, image[i].x)
        minY = minOf(minY, image[i].y)
        maxX = maxOf(maxX, image[i].x)
        maxY = maxOf(maxY, image[i].y)
    }
    // A weaker candidate can still make an otherwise acceptable solution ambiguous.
    if (hits < competingSolutionMinMatches || maxX - minX < 0.12 || maxY - minY < 0.12) return null
    val rms = sqrt(errorSquared / hits)
    return StarFrameSolution(centre, hits, rms).takeIf { rms <= 0.4 }
}
