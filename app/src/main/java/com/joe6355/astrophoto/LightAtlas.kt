package com.joe6355.astrophoto

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.InflaterInputStream
import kotlin.math.*

private const val KM_PER_DEGREE = 111.195
private fun wrapLon(lon: Double) = (lon + 180.0).mod(360.0) - 180.0

internal data class AtlasPoint(val lat: Double, val lon: Double) {
    fun distanceTo(other: AtlasPoint): Double {
        val x = sin(Math.toRadians(other.lat - lat) / 2)
        val y = sin(Math.toRadians(other.lon - lon) / 2)
        val a = x * x + cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * y * y
        return 2 * 6371.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun directionTo(other: AtlasPoint): String {
        val a = Math.toRadians(lat)
        val b = Math.toRadians(other.lat)
        val d = Math.toRadians(other.lon - lon)
        return compassDirection(Math.toDegrees(atan2(sin(d) * cos(b),
            cos(a) * sin(b) - sin(a) * cos(b) * cos(d))).mod(360.0))
    }
}

// Local equirectangular view. Both axes are measured in fractions of the viewport WIDTH.
internal data class AtlasView(val centre: AtlasPoint, val widthKm: Double) {
    private val latitudeSpan = widthKm / KM_PER_DEGREE
    private val longitudeSpan = latitudeSpan / cos(Math.toRadians(centre.lat)).coerceAtLeast(.12)
    fun x(lon: Double) = wrapLon(lon - centre.lon) / longitudeSpan
    fun y(lat: Double) = (centre.lat - lat) / latitudeSpan
    fun at(x: Double, y: Double) = AtlasPoint((centre.lat - y * latitudeSpan).coerceIn(-90.0, 90.0),
        wrapLon(centre.lon + x * longitudeSpan))
}

/** Decodes only a few 150 x 150 cells at a time; the global raster is never expanded in RAM. */
internal class LightAtlas(input: InputStream) {
    private val blob = input.use { it.readBytes() }
    private val header = ByteBuffer.wrap(blob)
    private val width: Int
    private val height: Int
    private val side: Int
    private val cache = object : LinkedHashMap<Int, ByteArray>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?) = size > 80
    }
    private var currentId = -1
    private var currentTile = ByteArray(0)

    init {
        require(header.int == 0x41504c31)
        width = header.int
        height = header.int
        side = header.int
        require(width == 14400 && height == 7200 && side == 150)
        val count = (width / side) * (height / side)
        require(header.getInt(16) == 16 + (count + 1) * 4 && header.getInt(16 + count * 4) == blob.size)
    }

    private fun tile(id: Int) = cache.getOrPut(id) {
        val offset = header.getInt(16 + 4 * id)
        val end = header.getInt(20 + 4 * id)
        require(end in offset + 1..blob.size)
        val bytes = ByteArray(side * side)
        DataInputStream(InflaterInputStream(ByteArrayInputStream(blob, offset, end - offset))).use {
            it.readFully(bytes)
            require(it.read() == -1)
        }
        bytes
    }

    private fun col(lon: Double) = floor((lon + 180) * width / 360).toInt().mod(width)
    private fun row(lat: Double) = floor((90 - lat) * height / 180).toInt().coerceIn(0, height - 1)

    private fun cell(x: Int, y: Int): Int {
        val id = (y / side) * (width / side) + x / side
        if (id != currentId) {
            currentTile = tile(id)
            currentId = id
        }
        return currentTile[(y % side) * side + x % side].toInt()
    }

    @Synchronized fun level(point: AtlasPoint) = cell(col(point.lon), row(point.lat))

    @Synchronized fun render(view: AtlasView, w: Int, h: Int, palette: IntArray, check: () -> Unit = {}): IntArray {
        require(w in 1..768 && h in 1..1024)
        val cols = IntArray(w) { x -> col(view.at((x + .5) / w - .5, 0.0).lon) }
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            check()
            val source = row(view.at(0.0, (y + .5 - h / 2.0) / w).lat)
            for (x in cols.indices) pixels[y * w + x] = palette[cell(cols[x], source)]
        }
        return pixels
    }

    // Prefer a lower index, then the closest candidate. Avoid isolated dark pixels and coasts.
    @Synchronized fun darkerNear(origin: AtlasPoint, check: () -> Unit = {}): AtlasPoint? {
        val original = level(origin)
        if (original !in 2..6) return null
        var best: AtlasPoint? = null
        var lowest = original
        var nearest = Double.POSITIVE_INFINITY
        val scan = AtlasView(origin, 180.0)
        val delta = ceil(abs(scan.at(.5, 0.0).let { wrapLon(it.lon - origin.lon) }) * width / 360).toInt()
        val ox = col(origin.lon)
        for (y in row(scan.at(0.0, -.5).lat)..row(scan.at(0.0, .5).lat)) {
            check()
            for (dx in -delta..delta) {
                val x = (ox + dx).mod(width)
                val rating = cell(x, y)
                if (rating !in 1 until original || rating > lowest) continue
                val point = AtlasPoint(90 - (y + .5) * 180 / height, (x + .5) * 360 / width - 180)
                val km = origin.distanceTo(point)
                if (km !in 5.0..80.0 || rating == lowest && km >= nearest) continue
                if ((-1..1).any { dy -> (-1..1).any { ix ->
                    cell((x + ix).mod(width), y + dy) !in 1..minOf(original - 1, rating + 1)
                } }) continue
                lowest = rating
                nearest = km
                best = point
            }
        }
        return best
    }
}
