package com.joe6355.astrophoto

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.*

internal data class SkyGuide(val place: PlannerPlace, val target: PlannerTarget)

internal data class FinderFrame(val optics: FinderOptics?)

internal data class FinderProjection(val right: Double, val up: Double, val distance: Double) {
    val centered get() = distance <= 4.0

    fun instruction(): String {
        if (centered) return "Цель в прицеле"
        if (distance > 150) return "Развернитесь по стрелке"
        val horizontal = if (abs(right) >= abs(up) * 0.5) if (right > 0) "правее" else "левее" else null
        val vertical = if (abs(up) >= abs(right) * 0.5) if (up > 0) "выше" else "ниже" else null
        return listOfNotNull(horizontal, vertical).joinToString(" и ").replaceFirstChar(Char::uppercase)
    }
}

/** Focal length in native preview pixels, after the camera crops the sensor to the stream aspect. */
internal data class FinderOptics(val fx: Double, val fy: Double, val width: Int, val height: Int, val sensorTurns: Int) {
    /** Offset in displayed pixels from the optical axis of a centre-cropped rear preview. */
    fun offset(target: FinderProjection, viewWidth: Float, viewHeight: Float, displayTurns: Int): Pair<Float, Float>? {
        if (target.distance >= 90.0 || viewWidth <= 0 || viewHeight <= 0) return null
        val swapped = (sensorTurns - displayTurns).mod(2) != 0
        val scale = max(viewWidth / (if (swapped) height else width), viewHeight / (if (swapped) width else height))
        val depth = cos(Math.toRadians(target.distance))
        return (scale * (if (swapped) fy else fx) * target.right / depth).toFloat() to
            (-scale * (if (swapped) fx else fy) * target.up / depth).toFloat()
    }
}

internal fun finderOptics(focalMm: Double, cropWidthMm: Double, cropHeightMm: Double,
                          width: Int, height: Int, sensorTurns: Int): FinderOptics? {
    if (width <= 0 || height <= 0 || listOf(focalMm, cropWidthMm, cropHeightMm).any { !it.isFinite() || it <= 0 }) return null
    val aspect = width.toDouble() / height
    val streamWidthMm = min(cropWidthMm, cropHeightMm * aspect)
    val streamHeightMm = min(cropHeightMm, cropWidthMm / aspect)
    return FinderOptics(focalMm * width / streamWidthMm, focalMm * height / streamHeightMm, width, height, sensorTurns)
}

/** Android's rotation matrix maps device X/Y/Z to magnetic east/north/up. The rear camera faces -Z. */
internal fun projectFinderTarget(azimuth: Double, altitude: Double, declination: Double,
                                 rotation: FloatArray, displayQuarterTurns: Int): FinderProjection {
    val az = Math.toRadians(azimuth - declination)
    val alt = Math.toRadians(altitude)
    val east = cos(alt) * sin(az)
    val north = cos(alt) * cos(az)
    val zenith = sin(alt)
    fun deviceAxis(axis: Int) = rotation[axis] * east + rotation[axis + 3] * north + rotation[axis + 6] * zenith
    val x = deviceAxis(0)
    val y = deviceAxis(1)
    val distance = Math.toDegrees(acos((-deviceAxis(2)).coerceIn(-1.0, 1.0)))
    return when (displayQuarterTurns) {
        1 -> FinderProjection(-y, x, distance)
        2 -> FinderProjection(-x, -y, distance)
        3 -> FinderProjection(y, -x, distance)
        else -> FinderProjection(x, y, distance)
    }
}

internal fun skyDirectionWords(azimuth: Double, altitude: Double): String {
    if (altitude < 0) return "Сейчас под горизонтом"
    if (altitude >= 75) return "Почти над головой"
    val direction = when (compassDirection(azimuth)) {
        "С" -> "на север"
        "СВ" -> "на северо-восток"
        "В" -> "на восток"
        "ЮВ" -> "на юго-восток"
        "Ю" -> "на юг"
        "ЮЗ" -> "на юго-запад"
        "З" -> "на запад"
        else -> "на северо-запад"
    }
    val height = when {
        altitude < 12 -> "у самого горизонта"
        altitude < 35 -> "невысоко над горизонтом"
        altitude < 55 -> "примерно на полпути от горизонта к зениту"
        else -> "высоко над горизонтом"
    }
    return "Смотрите $direction, $height"
}

internal sealed interface FinderAttitude {
    data object Waiting : FinderAttitude
    data object Unavailable : FinderAttitude
    class Reading(val rotation: FloatArray, val reliable: Boolean) : FinderAttitude
}

/** Subscribe only while the finder is visible. Game rotation lacks an absolute north reference. */
internal fun listenToFinder(manager: SensorManager, update: (FinderAttitude) -> Unit): () -> Unit {
    var gravity: FloatArray? = null
    var magnetic: FloatArray? = null
    var magneticAccuracy = SensorManager.SENSOR_STATUS_UNRELIABLE
    val listener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(event: SensorEvent) {
            val matrix = FloatArray(9)
            val reliable: Boolean
            when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(matrix, event.values)
                    val headingError = event.values.getOrNull(4) ?: -1f
                    reliable = event.accuracy > SensorManager.SENSOR_STATUS_UNRELIABLE && headingError < 0.44f
                }
                else -> {
                    when (event.sensor.type) {
                        Sensor.TYPE_ACCELEROMETER -> gravity = event.values.copyOf(3)
                        Sensor.TYPE_MAGNETIC_FIELD -> {
                            magnetic = event.values.copyOf(3)
                            magneticAccuracy = event.accuracy
                        }
                    }
                    if (!SensorManager.getRotationMatrix(matrix, null, gravity ?: return, magnetic ?: return)) return
                    reliable = magneticAccuracy > SensorManager.SENSOR_STATUS_UNRELIABLE
                }
            }
            if (matrix.all { it.isFinite() }) update(FinderAttitude.Reading(matrix, reliable))
        }
    }
    fun register(type: Int) = manager.getDefaultSensor(type)?.let {
        manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
    } == true
    if (!register(Sensor.TYPE_ROTATION_VECTOR) && !register(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) &&
        !(register(Sensor.TYPE_ACCELEROMETER) && register(Sensor.TYPE_MAGNETIC_FIELD))) {
        manager.unregisterListener(listener)
        update(FinderAttitude.Unavailable)
    }
    return { manager.unregisterListener(listener) }
}
