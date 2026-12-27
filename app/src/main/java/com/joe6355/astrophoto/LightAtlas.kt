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
    val latitudeSpan = widthKm / KM_PER_DEGREE
    val longitudeSpan = latitudeSpan / cos(Math.toRadians(centre.lat)).coerceAtLeast(.12)
    fun x(lon: Double) = wrapLon(lon - centre.lon) / longitudeSpan
    fun y(lat: Double) = (centre.lat - lat) / latitudeSpan
    fun at(x: Double, y: Double) = AtlasPoint((centre.lat - y * latitudeSpan).coerceIn(-90.0, 90.0),
        wrapLon(centre.lon + x * longitudeSpan))

    // The gesture centroid refers to the previous touch positions. Reproject the anchor
    // using the *new* latitude so a diagonal pinch stays under the fingers.
    fun transform(x: Double, y: Double, dx: Double, dy: Double, zoom: Double): AtlasView {
        val width = (widthKm / zoom).coerceIn(40.0, 640.0)
        val latitude = (centre.lat - y * latitudeSpan + (y + dy) * width / KM_PER_DEGREE).coerceIn(-90.0, 90.0)
        val newSpan = width / KM_PER_DEGREE / cos(Math.toRadians(latitude)).coerceAtLeast(.12)
        val longitude = wrapLon(centre.lon + x * longitudeSpan - (x + dx) * newSpan)
        return AtlasView(AtlasPoint(latitude, longitude), width)
    }
}

private const val CELLS_PER_DEGREE = 40
private const val WORLD_COLUMNS = 360 * CELLS_PER_DEGREE
private fun atlasColumn(lon: Double) = floor((lon + 180) * CELLS_PER_DEGREE).toInt()
private fun atlasRow(lat: Double) = floor((90 - lat) * CELLS_PER_DEGREE).toInt()

/** Cell-aligned, padded raster. Keep the raw classes separate from display interpolation. */
internal class AtlasGrid(
    private val firstColumn: Int, private val firstRow: Int, val width: Int, val height: Int,
    private val levels: ByteArray
) {
    val west = firstColumn.toDouble() / CELLS_PER_DEGREE - 180
    val north = 90 - firstRow.toDouble() / CELLS_PER_DEGREE
    val longitudeSpan = width.toDouble() / CELLS_PER_DEGREE
    val latitudeSpan = height.toDouble() / CELLS_PER_DEGREE

    fun level(point: AtlasPoint): Int? {
        val x = (atlasColumn(point.lon) - firstColumn).mod(WORLD_COLUMNS)
        val y = atlasRow(point.lat) - firstRow
        if (x >= width || y !in 0 until height) return null
        return levels[y * width + x].toInt()
    }

    // Leave room to fetch the next grid while this one is still visible.
    fun covers(view: AtlasView, aspect: Double): Boolean {
        val left = view.x(west)
        val top = view.y(north)
        return left <= -.62 && top <= -.62 * aspect &&
            left + longitudeSpan / view.longitudeSpan >= .62 &&
            top + latitudeSpan / view.latitudeSpan >= .62 * aspect
    }

    // At polar latitudes a wide grid can contain millions of cells. Bound only the
    // display buffers. The exact point lookup still uses the entire source grid.
    val bitmapWidth = minOf(width, 1024)
    val bitmapHeight = minOf(height, 1024)

    fun colors(palette: IntArray, check: () -> Unit = {}): IntArray {
        val pixels = IntArray(bitmapWidth * bitmapHeight)
        val columns = IntArray(bitmapWidth) { (2 * it + 1) * width / (2 * bitmapWidth) }
        // Smooth adjacent land classes only. Water and missing data are not brightness values.
        for (py in 0 until bitmapHeight) {
            check()
            val y = (2 * py + 1) * height / (2 * bitmapHeight)
            for (px in columns.indices) {
                val x = columns[px]
                val i = y * width + x
                val pixel = py * bitmapWidth + px
                val level = levels[i].toInt()
                if (level !in 1..6 || x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    pixels[pixel] = palette[level]
                    continue
                }
                var sum = level * 8
                for (offset in i - width..i + width step width) {
                    for (n in offset - 1..offset + 1) {
                        if (n == i) continue
                        val neighbor = levels[n].toInt()
                        sum += if (neighbor in 1..6) neighbor else level
                    }
                }
                val a = palette[sum / 16]
                val fraction = sum % 16
                if (fraction == 0) pixels[pixel] = a
                else {
                    val b = palette[sum / 16 + 1]
                    fun blend(shift: Int) = (((a ushr shift and 255) * (16 - fraction) +
                        (b ushr shift and 255) * fraction) / 16) shl shift
                    pixels[pixel] = (255 shl 24) or blend(16) or blend(8) or blend(0)
                }
            }
        }
        return pixels
    }
}

/** Decodes only a few 150 x 150 cells at a time; the global raster is never expanded in RAM. */
internal class LightAtlas(input: InputStream, val landmarks: AtlasLandmarks? = null) {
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

    private fun col(lon: Double) = atlasColumn(lon).mod(width)
    private fun row(lat: Double) = atlasRow(lat).coerceIn(0, height - 1)

    private fun cell(x: Int, y: Int): Int {
        val id = (y / side) * (width / side) + x / side
        if (id != currentId) {
            currentTile = tile(id)
            currentId = id
        }
        return currentTile[(y % side) * side + x % side].toInt()
    }

    @Synchronized fun level(point: AtlasPoint) = cell(col(point.lon), row(point.lat))

    // One sample per source cell, not per screen pixel. Copies whole runs from each tile.
    @Synchronized fun grid(view: AtlasView, aspect: Double, check: () -> Unit = {}): AtlasGrid {
        require(view.widthKm in 40.0..640.0 && aspect in .1..3.0)
        val left = atlasColumn(view.centre.lon - view.longitudeSpan)
        val top = atlasRow(view.centre.lat + view.latitudeSpan * aspect)
        val w = atlasColumn(view.centre.lon + view.longitudeSpan) - left + 1
        val h = atlasRow(view.centre.lat - view.latitudeSpan * aspect) - top + 1
        val levels = ByteArray(w * h)
        for (y in 0 until h) {
            check()
            val row = (top + y).coerceIn(0, height - 1)
            var x = 0
            while (x < w) {
                val column = (left + x).mod(width)
                val run = minOf(side - column % side, w - x)
                val start = row % side * side + column % side
                tile(row / side * (width / side) + column / side)
                    .copyInto(levels, y * w + x, start, start + run)
                x += run
            }
        }
        return AtlasGrid(left, top, w, h, levels)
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
