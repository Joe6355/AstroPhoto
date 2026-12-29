package com.joe6355.astrophoto

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlin.math.roundToInt

internal const val WEATHER_SOURCE = "https://api.met.no/weatherapi/locationforecast/2.0/documentation"
internal const val WEATHER_LICENSE = "https://creativecommons.org/licenses/by/4.0/"

internal data class CloudState(
    val forecast: CloudForecast? = null,
    val retryAt: Instant = Instant.EPOCH,
    val failed: Boolean = false
)

internal fun interface CloudSource {
    /** Opening a planner only reads the cache. Only an explicit user action can set update. */
    suspend fun load(place: PlannerPlace, update: Boolean): CloudState
}

internal fun decodeCloudForecast(body: String): CloudForecast {
    val properties = JSONObject(body).getJSONObject("properties")
    val issued = Instant.parse(properties.getJSONObject("meta").getString("updated_at"))
    val series = properties.getJSONArray("timeseries")
    val values = sortedMapOf<Instant, CloudSample>()
    for (index in 0 until series.length()) {
        val row = series.optJSONObject(index) ?: continue
        val time = try { Instant.parse(row.optString("time")) } catch (_: java.time.format.DateTimeParseException) { continue }
        val cover = row.optJSONObject("data")?.optJSONObject("instant")?.optJSONObject("details")
            ?.opt("cloud_area_fraction") as? Number ?: continue
        val amount = cover.toDouble().takeIf { it in 0.0..100.0 } ?: continue
        values[time] = CloudSample(time, amount.roundToInt())
    }
    require(values.isNotEmpty())
    return CloudForecast(issued, values.values.toList())
}

internal data class CloudResponse(
    val status: Int,
    val body: String? = null,
    val modified: String? = null,
    val expires: Long = 0L,
    val retryAfter: Long = 0L
)

private fun getClouds(cell: ForecastCell, modified: String?): CloudResponse {
    val url = URL("https://api.met.no/weatherapi/locationforecast/2.0/compact?${cell.query}")
    val http = url.openConnection() as HttpURLConnection
    try {
        http.instanceFollowRedirects = false
        http.useCaches = false
        http.connectTimeout = 7_000
        http.readTimeout = 9_000
        http.setRequestProperty("User-Agent", "AstroPhoto/${BuildConfig.VERSION_NAME} (https://github.com/Joe6355/AstroPhoto)")
        http.setRequestProperty("Accept", "application/json")
        if (modified != null) http.setRequestProperty("If-Modified-Since", modified)
        val status = http.responseCode
        if (status == 203) Log.w("CloudForecast", "MET Locationforecast API version deprecated")
        val response = if (status == 200 || status == 203) http.inputStream.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > 512 * 1024) throw IOException("Forecast too large")
                bytes.write(buffer, 0, count)
            }
            bytes.toString("UTF-8")
        } else null
        val retry = http.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(0, 86400)
            ?.let { System.currentTimeMillis() + it * 1000 } ?: http.getHeaderFieldDate("Retry-After", 0)
        return CloudResponse(status, response, http.getHeaderField("Last-Modified"), http.expiration, retry)
    } finally {
        http.disconnect()
    }
}

/** Compact private cache, keyed by rounded forecast cell, never by GPS coordinates or a place name. */
internal class MetCloudSource(
    private val dir: File,
    private val clock: () -> Instant = Instant::now,
    private val fetch: (ForecastCell, String?) -> CloudResponse = ::getClouds
) : CloudSource {
    constructor(context: Context) : this(File(context.cacheDir, "astro-clouds"))

    private data class Entry(val state: CloudState, val modified: String?)

    override suspend fun load(place: PlannerPlace, update: Boolean): CloudState = withContext(Dispatchers.IO) {
        lock.withLock {
            ensureActive()
            val cell = ForecastCell(place)
            // The on-disk expiry uses epoch milliseconds. Match it on the first fetch as well.
            val now = Instant.ofEpochMilli(clock().toEpochMilli())
            val file = AtomicFile(File(dir, "${cell.lat}_${cell.lon}.json"))
            val entry = read(file, now)
            if (!update || now < entry.state.retryAt) return@withLock entry.state
            val result = try {
                val response = fetch(cell, entry.modified)
                val forecast = when (response.status) {
                    304 -> requireNotNull(entry.state.forecast)
                    200, 203 -> decodeCloudForecast(requireNotNull(response.body))
                    else -> null
                }
                if (forecast != null && forecast.usable(now)) {
                    // MET asks clients outside the Nordic region to wait at least three hours.
                    val next = maxOf(now.plusSeconds(3 * 3600), Instant.ofEpochMilli(response.expires))
                    Entry(CloudState(forecast, next), if (response.status == 304) entry.modified else response.modified)
                } else {
                    val retry = if (response.status == 429 || response.status == 403) 3600L else 300L
                    val next = maxOf(now.plusSeconds(retry), Instant.ofEpochMilli(response.retryAfter))
                    Entry(CloudState(entry.state.forecast, next, failed = true), entry.modified)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed connection must never turn into a forecast of zero cloud cover.
                return@withLock entry.state.copy(failed = true)
            }
            try {
                write(file, result, now)
            } catch (_: IOException) {
                // The live result is still useful if Android cannot persist the cache.
            }
            result.state
        }
    }

    private fun read(file: AtomicFile, now: Instant): Entry {
        val empty = Entry(CloudState(), null)
        return try {
            val obj = JSONObject(String(file.readFully(), Charsets.UTF_8))
            val points = obj.getJSONArray("points")
            val samples = List(points.length()) {
                val row = points.getJSONArray(it)
                CloudSample(Instant.ofEpochSecond(row.getLong(0)), row.getInt(1).also { n -> require(n in 0..100) })
            }
            val forecast = CloudForecast(Instant.ofEpochSecond(obj.getLong("issued")), samples).takeIf { it.usable(now) }
            val failed = obj.optBoolean("failed")
            val retry = Instant.ofEpochMilli(obj.getLong("next"))
            if (forecast == null && !failed) empty else Entry(CloudState(forecast, retry, failed),
                obj.optString("modified").takeIf { forecast != null && it.isNotBlank() })
        } catch (_: Exception) {
            empty
        }
    }

    private fun write(file: AtomicFile, entry: Entry, now: Instant) {
        val state = entry.state
        val points = JSONArray()
        state.forecast?.samples?.forEach { points.put(JSONArray().put(it.at.epochSecond).put(it.percent)) }
        val obj = JSONObject().put("issued", state.forecast?.issued?.epochSecond ?: 0L)
            .put("next", state.retryAt.toEpochMilli()).put("failed", state.failed)
            .put("points", points).put("modified", entry.modified)
        dir.mkdirs()
        val out = file.startWrite()
        try {
            out.write(obj.toString().toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
        dir.listFiles()?.filter { it.extension == "json" && it != file.baseFile }
            ?.sortedByDescending { it.lastModified() }?.forEachIndexed { index, old ->
                if (index >= 11 || old.lastModified() < now.minusSeconds(86400).toEpochMilli()) old.delete()
            }
    }

    private companion object {
        val lock = Mutex()
    }
}
