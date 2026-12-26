package com.joe6355.astrophoto

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.InputStream
import java.time.DateTimeException
import java.time.ZoneId
import java.util.Locale
import java.util.zip.GZIPInputStream

internal class PlannerPlaceStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("astrophoto_planner_place", Context.MODE_PRIVATE))

    // Before 0.10.2 all users had to pick a place. Keep that place available in the picker.
    fun manualOverride() = if (prefs.getBoolean("manualOverride", false)) savedPlace() else null
    val permissionDenied: Boolean get() {
        if (prefs.contains("permissionDenied")) return prefs.getBoolean("permissionDenied", false)
        // Older builds only recorded the request. A selected device location proves it was granted.
        val usedDevice = if (prefs.contains("manualOverride")) !prefs.getBoolean("manualOverride", true)
            else prefs.getBoolean("device", false)
        return prefs.getBoolean("asked", false) && !usedDevice
    }

    fun recordPermission(granted: Boolean) = prefs.edit {
        remove("asked")
        if (granted) remove("permissionDenied") else putBoolean("permissionDenied", true)
    }

    fun savedPlace(): PlannerPlace? {
        val name = prefs.getString("name", null) ?: return null
        return customPlannerPlace(prefs.getString("latitude", "").orEmpty(),
            prefs.getString("longitude", "").orEmpty(), prefs.getString("zone", "").orEmpty())?.copy(name = name)
    }

    fun select(place: PlannerPlace, fromDevice: Boolean) = prefs.edit {
        remove("device")
        putBoolean("manualOverride", !fromDevice)
        if (fromDevice) {
            remove("asked")
            remove("permissionDenied")
            remove("name")
            remove("latitude")
            remove("longitude")
            remove("zone")
        } else {
            putString("name", place.name)
            putString("latitude", place.latitude.toString())
            putString("longitude", place.longitude.toString())
            putString("zone", place.zone.id)
        }
    }
}

private fun searchKey(value: String) = value.trim().lowercase(Locale.ROOT).replace('ё', 'е')

internal class PlannerCity(val place: PlannerPlace, latinName: String, val area: String) {
    private val nameKey = searchKey(place.name)
    private val latinKey = searchKey(latinName)

    fun exact(key: String) = nameKey == key || latinKey == key
    fun startsWith(key: String) = nameKey.startsWith(key) || latinKey.startsWith(key)
}

internal fun Context.plannerCitiesFromAssets() = readPlannerCities(assets.open("planner-cities.gzip"))

internal fun readPlannerCities(input: InputStream): List<PlannerCity> {
    val zones = mutableMapOf<String, ZoneId?>()
    val countries = mutableMapOf<String, String>()
    val russian = Locale.forLanguageTag("ru")
    return GZIPInputStream(input).bufferedReader().useLines { rows ->
        rows.mapNotNull { line ->
            val fields = line.split('\t')
            val zone = zones.getOrPut(fields[4]) {
                try { ZoneId.of(fields[4]) } catch (_: DateTimeException) { null }
            } ?: return@mapNotNull null
            val country = countries.getOrPut(fields[2]) {
                Locale.Builder().setRegion(fields[2]).build().getDisplayCountry(russian)
            }
            val area = listOf(fields[3], country).filter(String::isNotBlank).distinct().joinToString(", ")
            PlannerCity(PlannerPlace(fields[0], fields[5].toDouble(), fields[6].toDouble(), zone), fields[1], area)
        }.toList()
    }
}

internal fun searchPlannerCities(cities: List<PlannerCity>, query: String, limit: Int = 12): List<PlannerCity> {
    val key = searchKey(query)
    if (key.isEmpty()) return emptyList()
    // The index is ordered by population. Exact names take precedence over prefixes.
    val exact = ArrayList<PlannerCity>()
    val prefixes = ArrayList<PlannerCity>()
    for (city in cities) {
        if (city.exact(key)) {
            exact += city
            if (exact.size == limit) return exact
        } else if (prefixes.size < limit && city.startsWith(key)) prefixes += city
    }
    return exact + prefixes.take(limit - exact.size)
}
