package com.joe6355.astrophoto

import com.joe6355.astrophoto.processing.jpeg.v2.model.DetectedStar
import com.joe6355.astrophoto.processing.jpeg.v2.registration.PerspectiveRotationGeometry
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

internal const val PHOTO_STAR_MIN_MATCHES = 12
internal const val PHOTO_STAR_MAX_DETECTIONS = 176

internal sealed interface PhotoMarker {
    val name: String
    val target: PlannerTarget?
}

internal data class PhotoStarLabel(val x: Float, val y: Float, override val name: String,
    val catalogueIndex: Int, val direction: StarRay, override val target: PlannerTarget?) : PhotoMarker

internal data class PhotoSkyObject(override val target: PlannerTarget, val point: PhotoPoint) : PhotoMarker {
    override val name: String get() = target.label.substringAfterLast(' ').takeIf { it.matches(messierName) } ?: target.label
}

private val messierName = Regex("M[0-9]+")

internal data class PhotoStarSolution(
    val centre: StarRay,
    val matchedStars: Int,
    val labels: List<PhotoStarLabel>,
    val figures: List<PhotoSkyFigure>,
    val objects: List<PhotoSkyObject> = emptyList(),
    val namedStars: Set<PlannerTarget> = emptySet()
)

/** HYG triangle sides, stored in half-degree bins. The three vertices oppose the sorted sides. */
internal class PhotoStarPatterns private constructor(
    val verificationCount: Int,
    val brightCount: Int,
    private val keys: IntArray,
    private val vertices: ShortArray
) {
    fun firstAtOrAfter(key: Int): Int {
        var low = 0
        var high = keys.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (keys[middle] < key) low = middle + 1 else high = middle
        }
        return low
    }

    fun keyAt(index: Int): Int = keys.getOrElse(index) { Int.MAX_VALUE }
    fun vertexAt(index: Int, vertex: Int): Int = vertices[index * 3 + vertex].toInt() and 0xffff

    companion object {
        const val ASSET = "photo-star-patterns.bin"

        fun read(input: InputStream, catalogueSize: Int): PhotoStarPatterns =
            DataInputStream(input.buffered()).use { data ->
                require(data.readInt() == 0x41505332) // APS2
                val patternStarCount = data.readInt()
                val verificationCount = data.readInt()
                val brightCount = data.readInt()
                val size = data.readInt()
                require(brightCount in 3..patternStarCount && patternStarCount <= verificationCount &&
                    verificationCount <= catalogueSize)
                require(size in 1..1_000_000)
                val keys = IntArray(size)
                val vertices = ShortArray(size * 3)
                for (i in keys.indices) {
                    keys[i] = data.readInt()
                    require(keys[i] >= 0 && (i == 0 || keys[i] >= keys[i - 1]))
                    for (j in 0..2) {
                        val vertex = data.readUnsignedShort()
                        require(vertex < patternStarCount)
                        vertices[i * 3 + j] = vertex.toShort()
                    }
                }
                require(data.read() == -1)
                PhotoStarPatterns(verificationCount, brightCount, keys, vertices)
            }
    }
}

private val photoCentre = StarRay(0.0, 0.0, -1.0)
private val photoRight = StarRay(1.0, 0.0, 0.0)
private val samePlate = cos(Math.toRadians(1.0))
private val sameTriangle = cos(Math.toRadians(0.58))
private val planeToleranceSquared = 1.0 - sameTriangle * sameTriangle + 1e-12
private const val PRECISE_TOLERANCE = 0.28
private const val MAX_RMS = 0.18
private const val MIN_TIGHT_MATCHES = 9
private const val MIN_BRIGHT_MATCHES = 8
private const val EARLY_MATCHES = 18
private val tightLimit = cos(Math.toRadians(0.15))
private val photoFixedTargets by lazy {
    PlannerTarget.entries.mapNotNull { target -> target.photoFixedDirection()?.let { target to it } }
        .partition { (target, _) -> target.isDeepSky }
}

internal fun StarRay.catalogueTarget(): PlannerTarget? =
    photoFixedTargets.second.firstOrNull { (this dot it.second) >= samePhotoStar }?.first

internal data class PhotoPoint(val x: Float, val y: Float) {
    fun ray(width: Int, height: Int, focal: Double) = withRay(width, height, focal, ::StarRay)

    inline fun <T> withRay(width: Int, height: Int, focal: Double, result: (Double, Double, Double) -> T): T {
        val a = (x - 0.5) * width / focal
        val b = (0.5 - y) * height / focal
        val scale = 1.0 / sqrt(a * a + b * b + 1.0)
        return result(a * scale, b * scale, -scale)
    }
}

private data class PhotoTriangle(val a: Int, val b: Int, val c: Int, val short: Double,
    val mid: Double, val long: Double)

private data class PhotoPlate(val camera: StarBasis, val sky: StarBasis, val focal: Double) {
    fun skyDirection(ray: StarRay): StarRay = sky.direction(camera.coordinates(ray))
    val centre get() = skyDirection(photoCentre)
    val right get() = skyDirection(photoRight)

    inline fun <T> project(point: PhotoPoint, width: Int, height: Int, result: (Double, Double, Double) -> T): T =
        point.withRay(width, height, focal) { x, y, z ->
            camera.coordinates(x, y, z) { a, b, c -> sky.direction(a, b, c, result) }
        }

    fun imagePoint(ray: StarRay, width: Int, height: Int): PhotoPoint? {
        val cameraRay = camera.direction(sky.coordinates(ray))
        val depth = -cameraRay.z
        if (depth <= 0.0) return null
        val x = (0.5 + cameraRay.x * focal / (width * depth)).toFloat()
        val y = (0.5 - cameraRay.y * focal / (height * depth)).toFloat()
        return if (x >= 0f && x < 1f && y >= 0f && y < 1f) PhotoPoint(x, y) else null
    }

    fun agreesWith(other: PhotoPlate): Boolean =
        (centre dot other.centre) > samePlate && (right dot other.right) > samePlate
}

private data class VerifiedPhotoPlate(val plate: PhotoPlate, val count: Int, val squaredError: Double)

private val photoPlateOrder = compareByDescending<VerifiedPhotoPlate> { it.count }.thenBy { it.squaredError }

/** Estimates focal scale and orientation from triangles, then tests individual detected stars. */
internal class PhotoStarMatcher(
    private val directions: List<StarRay>,
    private val patterns: PhotoStarPatterns,
    private val names: Map<Int, String>
) {
    private val verificationStars = NearbyPhotoStars(directions, 0 until patterns.verificationCount, PRECISE_TOLERANCE)
    private val brightStars = NearbyPhotoStars(directions, 0 until patterns.brightCount, 0.19)
    private val allStars by lazy { NearbyPhotoStars(directions, directions.indices, 0.24) }
    private val namedStars by lazy {
        NearbyPhotoStars(directions, names.keys.filterNot { names.getValue(it).startsWith("HIP ") }, 0.018)
    }

    fun solve(stars: List<DetectedStar>, width: Int, height: Int, equivalentFocal: Double?,
        checkCancelled: () -> Unit = {}): PhotoStarSolution? {
        if (stars.size < PHOTO_STAR_MIN_MATCHES) return null
        val points = stars.take(PHOTO_STAR_MAX_DETECTIONS).map {
            PhotoPoint((it.x + 0.5f) / width, (it.y + 0.5f) / height)
        }
        val verification = points.take(42)
        val hypotheses = if (equivalentFocal != null && equivalentFocal in 13.0..180.0) {
            listOf(equivalentFocal to 0.52) + listOf(0.94, 1.06, 0.88, 1.12).map { equivalentFocal * it to 0.95 }
        } else {
            listOf(28, 26, 30, 24, 32, 22, 34, 20, 36, 38, 18, 41, 44, 16, 47, 51, 55, 60, 65, 70, 15, 76, 82, 90)
                .map { it.toDouble() to 0.95 }
        }
        val fits = mutableListOf<VerifiedPhotoPlate>()
        val used = IntArray(verification.size)
        for ((equivalent, searchTolerance) in hypotheses) {
            val focal = PerspectiveRotationGeometry.from35mmEquivalent(width, height, equivalent)
                ?.focalPixels ?: continue
            val approximate = verification.map { it.ray(width, height, focal) }
            val largerFocal = approximate.take(20).indices.map { verification[it].ray(width, height, focal * 1.01) }
            val angles = Array(largerFocal.size) { a ->
                DoubleArray(largerFocal.size) { b -> approximate[a].angleTo(approximate[b]) }
            }
            // Introduce triangles in detector order so stronger detections are tested first.
            for (k in largerFocal.indices) for (j in 1 until k) for (i in 0 until j) {
                checkCancelled()
                val triangle = triangle(angles, i, j, k) ?: continue
                val (a, b, c, short, mid, long) = triangle
                val longRate = (largerFocal[a].angleTo(largerFocal[b]) - long) * 100
                // A positive focal adjustment cannot reverse the triangle's handedness.
                val normal = approximate[a] cross approximate[b]
                val handedness = normal dot approximate[c]
                val smallBins = bins(short, searchTolerance)
                for (l in bins(long, searchTolerance)) for (m in bins(mid, searchTolerance)) {
                    val prefix = (l shl 14) or (m shl 7)
                    val last = prefix or smallBins.last
                    var index = patterns.firstAtOrAfter(prefix or smallBins.first)
                    while (patterns.keyAt(index) <= last) {
                        val first = directions[patterns.vertexAt(index, 0)]
                        val second = directions[patterns.vertexAt(index, 1)]
                        val third = directions[patterns.vertexAt(index, 2)]
                        index++
                        // Even a unit normal projects a point within 0.58° by at most
                        // sin(0.58°) across its plane. Leave near-planar cases to the exact test.
                        val nx = first.y * second.z - first.z * second.y
                        val ny = first.z * second.x - first.x * second.z
                        val nz = first.x * second.y - first.y * second.x
                        val side = nx * third.x + ny * third.y + nz * third.z
                        if (side * handedness < 0 && side * side > planeToleranceSquared * (nx * nx + ny * ny + nz * nz)) continue
                        val shift = (first.angleTo(second) - long) / longRate
                        if (abs(shift) > 0.12) continue
                        val adjusted = focal * (1 + shift)
                        val camera = StarBasis(points[a].ray(width, height, adjusted), points[b].ray(width, height, adjusted))
                        val sky = StarBasis(first, second)
                        if ((sky.direction(camera.coordinates(points[c].ray(width, height, adjusted))) dot third) < sameTriangle) continue
                        val plate = PhotoPlate(camera, sky, adjusted)
                        val initial = verify(plate, verification, width, height, used) ?: continue
                        val same = fits.indexOfFirst { initial.plate.agreesWith(it.plate) }
                        if (same >= 0 && photoPlateOrder.compare(initial, fits[same]) >= 0) continue
                        val refined = refine(plate, points, width, height) ?: continue
                        val score = verify(refined, verification, width, height, used) ?: initial
                        if (same < 0) fits += score
                        else if (photoPlateOrder.compare(score, fits[same]) < 0) fits[same] = score
                    }
                }
                val strong = accepted(fits, EARLY_MATCHES, margin = 3)
                if (strong != null) {
                    solution(strong, points, width, height)?.let { return it }
                    fits.remove(strong)
                }
            }
            val good = accepted(fits, PHOTO_STAR_MIN_MATCHES, margin = 2)
            if (good != null) {
                solution(good, points, width, height)?.let { return it }
                fits.remove(good)
            }
        }
        return null
    }

    private fun triangle(angles: Array<DoubleArray>, i: Int, j: Int, k: Int): PhotoTriangle? {
        val ij = angles[i][j]
        val ik = angles[i][k]
        val jk = angles[j][k]
        val short = minOf(ij, ik, jk)
        val long = maxOf(ij, ik, jk)
        val mid = ij + ik + jk - short - long
        if (short < 2.0 || long > 30.0 || short + mid - long < 0.7 ||
            mid - short < 0.35 || long - mid < 0.35) return null
        val a = when (short) { ij -> k; ik -> j; else -> i }
        val c = when (long) { ij -> k; ik -> j; else -> i }
        return PhotoTriangle(a, i + j + k - a - c, c, short, mid, long)
    }

    private fun bins(angle: Double, margin: Double): IntRange =
        floor((angle - margin) * 2).toInt().coerceAtLeast(0)..floor((angle + margin) * 2).toInt()

    private fun verify(plate: PhotoPlate, points: List<PhotoPoint>, width: Int, height: Int,
        used: IntArray): VerifiedPhotoPlate? {
        var count = 0
        var tight = 0
        var squaredError = 0.0
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        for ((i, point) in points.withIndex()) {
            val remaining = points.size - i
            if (count + remaining < PHOTO_STAR_MIN_MATCHES || tight + remaining < MIN_TIGHT_MATCHES) return null
            plate.project(point, width, height) { x, y, z ->
                val index = verificationStars.find(x, y, z)
                if (index < 0 || (0 until count).any { used[it] == index }) return@project
                used[count++] = index
                val star = directions[index]
                val dot = x * star.x + y * star.y + z * star.z
                if (dot >= tightLimit) tight++
                val difference = Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0)))
                squaredError += difference * difference
                minX = minOf(minX, point.x)
                minY = minOf(minY, point.y)
                maxX = maxOf(maxX, point.x)
                maxY = maxOf(maxY, point.y)
            }
        }
        if (count < PHOTO_STAR_MIN_MATCHES || tight < MIN_TIGHT_MATCHES || maxX - minX < 0.19f || maxY - minY < 0.19f ||
            sqrt(squaredError / count) > MAX_RMS) return null
        return VerifiedPhotoPlate(plate, count, squaredError)
    }

    private fun accepted(fits: List<VerifiedPhotoPlate>, minimum: Int, margin: Int): VerifiedPhotoPlate? {
        val best = fits.minWithOrNull(photoPlateOrder) ?: return null
        if (best.count < minimum || fits.any { it !== best && best.count - it.count < margin }) return null
        return best
    }

    /** Check for independently detected bright stars and fit from their averaged directions. */
    private fun refine(plate: PhotoPlate, points: List<PhotoPoint>, width: Int, height: Int): PhotoPlate? {
        val evidence = mutableMapOf<Int, Pair<PhotoPoint, Double>>()
        for (point in points) {
            val ray = plate.skyDirection(point.ray(width, height, plate.focal))
            val index = brightStars.find(ray)
            if (index < 0) continue
            val similarity = ray dot directions[index]
            if (similarity > (evidence[index]?.second ?: 0.0)) evidence[index] = point to similarity
        }
        if (evidence.size < MIN_BRIGHT_MATCHES) return null
        val pairs = evidence.entries.map { (index, match) -> match.first to directions[index] }
        val initial = pairs.map { it.first.ray(width, height, plate.focal) }
        val farther = pairs.map { it.first.ray(width, height, plate.focal * 1.01) }
        val shifts = buildList {
            for (i in pairs.indices) for (j in 0 until i) {
                val angle = initial[i].angleTo(initial[j])
                if (angle < 12.0) continue
                val rate = (farther[i].angleTo(farther[j]) - angle) * 100
                add((pairs[i].second.angleTo(pairs[j].second) - angle) / rate)
            }
        }.sorted()
        val focal = plate.focal * (1 + (shifts.getOrNull(shifts.size / 2) ?: 0.0).coerceIn(-0.025, 0.025))
        val zero = StarRay(0.0, 0.0, 0.0)
        var imageMean = zero
        var skyMean = zero
        var imageRight = zero
        var skyRight = zero
        val ySpread = pairs.maxOf { it.first.y } - pairs.minOf { it.first.y }
        val xSpread = pairs.maxOf { it.first.x } - pairs.minOf { it.first.x }
        if (minOf(xSpread, ySpread) < 0.19f) return null
        for ((point, star) in pairs) {
            val weight = if (xSpread >= ySpread) point.x - 0.5 else point.y - 0.5
            val ray = point.ray(width, height, focal)
            imageMean += ray
            skyMean += star
            imageRight += ray * weight
            skyRight += star * weight
        }
        return PhotoPlate(StarBasis(imageMean.unit(), imageRight), StarBasis(skyMean.unit(), skyRight), focal)
    }

    private fun solution(fit: VerifiedPhotoPlate, points: List<PhotoPoint>, width: Int, height: Int): PhotoStarSolution? {
        // Star labels use measured points. Prefer bright stars when their labels would overlap.
        val plate = fit.plate
        val matches = mutableMapOf<Int, Pair<PhotoPoint, Double>>()
        for (point in points) {
            val direction = plate.skyDirection(point.ray(width, height, plate.focal))
            val closest = allStars.find(direction)
            if (closest < 0) continue
            // Resolve catalogued components closer than the image can separate to the visible named star.
            val closeName = namedStars.find(directions[closest])
            val index = if (closeName >= 0) closeName else closest
            val similarity = direction dot directions[index]
            if (similarity > (matches[index]?.second ?: 0.0) &&
                (similarity >= tightLimit || names[index]?.startsWith("HIP ") == false)) {
                matches[index] = point to similarity
            }
        }
        // A dense catalogue region can agree with a handful of random points. The rest of the
        // measured field must also support the solution before any label is displayed.
        if (matches.size < PHOTO_STAR_MIN_MATCHES || matches.size < points.size * 0.45) return null
        val deepSkyTargets = photoFixedTargets.first
        val matchedTargets = matches.keys.associateWith { index ->
            directions[index].catalogueTarget()
        }
        val labels = matches.entries.sortedBy { it.key }.mapNotNull { (index, match) ->
            names[index]?.let { name ->
                PhotoStarLabel(match.first.x, match.first.y, name, index, directions[index], matchedTargets[index])
            }
        }.sortedBy { it.name.startsWith("HIP ") }
        val figures = photoSkyFigures(directions, matches.mapValues { it.value.first })
        val objects = deepSkyTargets.mapNotNull { (target, direction) ->
            plate.imagePoint(direction, width, height)?.let { PhotoSkyObject(target, it) }
        }
        val namedStars = matchedTargets.values.filterNotNullTo(mutableSetOf())
        return PhotoStarSolution(plate.centre, matches.size, labels, figures, objects, namedStars)
    }
}

/**
 * A match within the angular tolerance is at most one chord away on each axis.
 * Index every XY cell touched by that box, then test the original 3D dot product.
 * Each cell retains the former X ordering, including the tie-break for equal scores.
 */
internal class NearbyPhotoStars(private val stars: List<StarRay>, indices: Iterable<Int>, tolerance: Double) {
    private val limit = cos(Math.toRadians(tolerance))
    private val chord = 2 * sin(Math.toRadians(tolerance) * 0.5)
    private val starts = IntArray(SIDE * SIDE + 1)
    private val entries: IntArray

    init {
        val sorted = indices.sortedBy { stars[it].x }
        for (index in sorted) forCells(stars[index]) { starts[it + 1]++ }
        for (i in 1 until starts.size) starts[i] += starts[i - 1]
        entries = IntArray(starts.last())
        val next = starts.copyOf()
        for (index in sorted) forCells(stars[index]) { entries[next[it]++] = index }
    }

    private fun cell(value: Double) = ((value + 1.0) * (SIDE / 2)).toInt().coerceIn(0, SIDE - 1)

    private inline fun forCells(star: StarRay, add: (Int) -> Unit) {
        for (y in cell(star.y - chord)..cell(star.y + chord)) {
            for (x in cell(star.x - chord)..cell(star.x + chord)) add(y * SIDE + x)
        }
    }

    fun find(direction: StarRay) = find(direction.x, direction.y, direction.z)

    fun find(x: Double, y: Double, z: Double): Int {
        val cell = cell(y) * SIDE + cell(x)
        var best = limit
        var index = -1
        for (i in starts[cell] until starts[cell + 1]) {
            val star = entries[i]
            val ray = stars[star]
            val dot = x * ray.x + y * ray.y + z * ray.z
            if (dot > best) { best = dot; index = star }
        }
        return index
    }

    private companion object { const val SIDE = 128 }
}
