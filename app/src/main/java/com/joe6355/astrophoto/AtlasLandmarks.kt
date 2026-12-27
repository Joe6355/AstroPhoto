package com.joe6355.astrophoto

import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.floor

/** Offline Natural Earth references, independent of the VIIRS sampling and darker-site search. */
internal class AtlasLandmarks(input: InputStream) {
    private val source = ByteBuffer.wrap(input.use { it.readBytes() })

    enum class Kind { RIVER, HIGHWAY, ROAD }
    fun interface Segment {
        // Normalised grid coordinates. Endpoints of crossing segments may be outside 0..1.
        fun line(kind: Kind, x0: Float, y0: Float, x1: Float, y1: Float)
    }

    init {
        require(source.int == 0x41504731)
        require(source.getInt(4) == 4 + 4 * (72 * 36 + 1))
        require(source.getInt(4 + 4 * 72 * 36) == source.limit())
    }

    fun visit(grid: AtlasGrid, majorOnly: Boolean, check: () -> Unit = {}, output: Segment) {
        val data = source.duplicate()
        // The packer indexes each segment by midpoint, at most half a degree from either end.
        val left = grid.west + 180
        val top = 90 - grid.north
        fun first(start: Double) = floor((start - .5) / 5).toInt()
        fun last(end: Double) = floor((end + .5) / 5).toInt()
        for (row in maxOf(0, first(top))..minOf(35, last(top + grid.latitudeSpan))) {
            for (col in first(left)..last(left + grid.longitudeSpan)) {
                check()
                val offset = 4 + 4 * (row * 72 + col.mod(72))
                val end = data.getInt(offset + 4)
                data.position(data.getInt(offset))
                val dx = col * 5 - left
                val dy = row * 5 - top
                while (data.position() < end) {
                    val header = data.short.toInt() and 0xffff
                    val kind = Kind.entries[header ushr 14]
                    val count = header and 0x3fff
                    require(count >= 2 && data.position() + 4 * count <= end)
                    if (majorOnly && kind == Kind.ROAD) {
                        data.position(data.position() + 4 * count)
                        continue
                    }
                    var lastX = 0f
                    var lastY = 0f
                    repeat(count) { i ->
                        val x = ((dx + data.short / 1000.0) / grid.longitudeSpan).toFloat()
                        val y = ((dy + data.short / 1000.0) / grid.latitudeSpan).toFloat()
                        if (i > 0 && maxOf(x, lastX) >= 0 && minOf(x, lastX) <= 1 &&
                            maxOf(y, lastY) >= 0 && minOf(y, lastY) <= 1) {
                            output.line(kind, lastX, lastY, x, y)
                        }
                        lastX = x
                        lastY = y
                    }
                }
            }
        }
    }
}
