package com.joe6355.astrophoto

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.InputStream
import java.lang.ref.SoftReference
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

// The picker and the atlas share the same immutable catalogue. Keep no Activity or selected
// location here and let Android reclaim the index when a capture needs the memory.
private var cachedCities: SoftReference<List<PlannerCity>>? = null

@Synchronized
internal fun Context.plannerCitiesFromAssets(): List<PlannerCity> =
    cachedCities?.get() ?: readPlannerCities(assets.open("planner-cities.gzip")).also {
        cachedCities = SoftReference(it)
    }

internal fun readPlannerCities(input: InputStream): List<PlannerCity> {
    val zones = HashMap<String, ZoneId?>()
    val countries = HashMap<String, String>()
    val areas = HashMap<String, String>()
    val russian = Locale.forLanguageTag("ru")
    val cities = ArrayList<PlannerCity>(38_000)
    // The map and picker open the same population-ordered TSV. Avoid allocating
    // lists, sets and a duplicate full area name for every city on cold start.
    GZIPInputStream(input, 32 * 1024).bufferedReader().use { rows ->
        while (true) {
            val line = rows.readLine() ?: break
            val nameEnd = line.indexOf('\t')
            val latinEnd = line.indexOf('\t', nameEnd + 1)
            val countryEnd = line.indexOf('\t', latinEnd + 1)
            val regionEnd = line.indexOf('\t', countryEnd + 1)
            val zoneEnd = line.indexOf('\t', regionEnd + 1)
            val latitudeEnd = line.indexOf('\t', zoneEnd + 1)
            val zoneId = line.substring(regionEnd + 1, zoneEnd)
            val zone = zones.getOrPut(zoneId) {
                try { ZoneId.of(zoneId) } catch (_: DateTimeException) { null }
            } ?: continue
            val area = areas.getOrPut(line.substring(latinEnd + 1, regionEnd)) {
                val code = line.substring(latinEnd + 1, countryEnd)
                val country = countries.getOrPut(code) {
                    Locale.Builder().setRegion(code).build().getDisplayCountry(russian)
                }
                val region = line.substring(countryEnd + 1, regionEnd)
                when {
                    region.isBlank() -> country
                    country.isBlank() || country == region -> region
                    else -> "$region, $country"
                }
            }
            val place = PlannerPlace(line.substring(0, nameEnd),
                line.substring(zoneEnd + 1, latitudeEnd).toDouble(), line.substring(latitudeEnd + 1).toDouble(), zone)
            cities.add(PlannerCity(place, line.substring(nameEnd + 1, latinEnd), area))
        }
    }
    return cities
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
