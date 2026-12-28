package com.joe6355.astrophoto

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import java.util.Locale

// One representation for the selected point, the clipboard and the route destination.
private fun degrees(value: Double) = String.format(Locale.ROOT, "%.5f", value)

internal fun AtlasPoint.coordinates() = "${degrees(lat)}, ${degrees(lon)}"

internal fun AtlasPoint.openDirections(launch: (Intent) -> Unit): Boolean {
    val latitude = degrees(lat)
    val longitude = degrees(lon)
    val destination = "$latitude%2C$longitude"
    val maps = "https://yandex.ru/maps/?mode=routes&rtext=~$destination&rtt=auto"
    // Supply only the destination. The navigation app decides where to start.
    // Trying ACTION_VIEW directly avoids broad package visibility permissions.
    fun open(url: String, app: String? = null): Boolean = try {
        launch(Intent(Intent.ACTION_VIEW, url.toUri()).setPackage(app))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
    return open("yandexnavi://build_route_on_map?lat_to=$latitude&lon_to=$longitude", "ru.yandex.yandexnavi") ||
        open(maps, "ru.yandex.yandexmaps") ||
        open("https://www.google.com/maps/dir/?api=1&destination=$destination&travelmode=driving",
            "com.google.android.apps.maps") ||
        open(maps)
}
