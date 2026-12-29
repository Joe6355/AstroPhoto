package com.joe6355.astrophoto

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MetCloudSourceDeviceTest {
    private val now = Instant.parse("2026-12-29T00:00:00Z")
    private val site = plannerCities.first()
    private val cache get() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "forecast-test-${System.nanoTime()}")
    private val body = """
        {"properties":{"meta":{"updated_at":"2026-12-28T22:00:00Z"},"timeseries":[
            {"time":"2026-12-29T06:00:00Z","data":{"instant":{"details":{"cloud_area_fraction":87.9}}}},
            {"time":"2026-12-29T00:00:00Z","data":{"instant":{"details":{"cloud_area_fraction":0}}}},
            {"time":"2026-12-29T03:00:00Z","data":{"instant":{"details":{"cloud_area_fraction":null}}}},
            {"time":"2026-12-29T04:00:00Z","data":{"instant":{"details":{"cloud_area_fraction":120}}}},
            {"time":"bad-date","data":{"instant":{"details":{"cloud_area_fraction":32}}}},
            {"time":"2026-12-29T05:00:00Z","data":{"next_1_hours":{"details":{"cloud_area_fraction":0}}}}
        ]}}
    """.trimIndent()

    @Test fun infoLinksKeepSourceLicenseAndPrivacyContactWithoutOpeningAnExternalApp() {
        val opened = mutableListOf<String?>()
        var installed = true
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun startActivity(intent: Intent) {
                if (!installed) throw ActivityNotFoundException()
                assertEquals(Intent.ACTION_VIEW, intent.action)
                opened += intent.dataString
            }
        }
        val allowed = listOf(WEATHER_SOURCE, WEATHER_LICENSE, "mailto:example@example.com")
        for (link in allowed) assertTrue(openInfoLink(context, link))
        assertFalse(openInfoLink(context, "file:///test"))
        installed = false
        assertFalse(openInfoLink(context, WEATHER_SOURCE))
        assertEquals(allowed, opened)
    }

    @Test fun handlesActualFieldShapeWithoutInventingClouds() {
        val result = decodeCloudForecast(body)
        assertEquals(now.minusSeconds(7200), result.issued)
        assertEquals(listOf(CloudSample(now, 0), CloudSample(now.plusSeconds(21600), 88)), result.samples)
        assertTrue(runCatching { decodeCloudForecast("{}") }.isFailure)
    }

    /** Explicit external smoke check on a public city, never the device location. */
    @Test fun liveCityAndDiskCache() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("metLive") == "1")
        val city = plannerCities.single { it.name == "Москва" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val live = MetCloudSource(context).load(city, true)
        val data = requireNotNull(live.forecast)
        assertFalse(live.failed)
        assertTrue(data.usable(Instant.now()))
        assertTrue(data.samples.size > 24)
        assertEquals(live, MetCloudSource(context).load(city, false))
        android.util.Log.i("AstroMetTest", "Issued ${data.issued}, ${data.samples.size} readings")
    }

    @Test fun openingIsOfflineAndRefreshRespectsCellExpiryAndConditionalGet() = runBlocking {
        var clock = now
        val directory = cache
        val tag = "Mon, 28 Dec 2026 22:00:00 GMT"
        val calls = mutableListOf<String?>()
        fun source() = MetCloudSource(directory, { clock }) { cell, previous ->
            assertEquals("lat=56.8&lon=60.6", cell.query)
            calls += previous
            if (previous == null) CloudResponse(200, body, tag, now.plusSeconds(14400).toEpochMilli())
            else CloudResponse(304)
        }
        assertNull(source().load(site, false).forecast)
        assertTrue(calls.isEmpty())
        val first = source().load(site, true)
        assertNotNull(first.forecast)
        assertEquals(now.plusSeconds(14400), first.retryAt)
        assertNull(source().load(plannerCities[1], false).forecast)
        assertEquals(first, source().load(site, false))
        clock = now.plusSeconds(14399)
        assertEquals(first, source().load(site.copy(latitude = 56.81), true))
        assertEquals(1, calls.size)
        clock = now.plusSeconds(14400)
        val checked = source().load(site, true)
        assertEquals(listOf(null, tag), calls)
        assertEquals(first.forecast, checked.forecast)
        assertEquals(clock.plusSeconds(10800), checked.retryAt)
        assertFalse(checked.failed)
    }

    @Test fun offlineKeepsOnlyUsefulForecastAndRetryDoesNotSpam() = runBlocking {
        var clock = now.plusNanos(211_000)
        var calls = 0
        val source = MetCloudSource(cache, { clock }) { _, _ ->
            when (++calls) {
                1 -> CloudResponse(200, body)
                2 -> throw IOException("offline")
                else -> CloudResponse(429, retryAfter = clock.plusSeconds(4800).toEpochMilli())
            }
        }
        val first = source.load(site, true)
        assertEquals(now.plusSeconds(10800), first.retryAt)
        assertEquals(first, source.load(site, false))
        clock = first.retryAt
        val offline = source.load(site, true)
        assertTrue(offline.failed)
        assertEquals(first.forecast, offline.forecast)
        val limited = source.load(site, true)
        assertTrue(limited.failed)
        assertEquals(clock.plusSeconds(4800), limited.retryAt)
        assertEquals(limited, source.load(site, true))
        assertEquals(3, calls)
        clock = now.plusSeconds(86400)
        assertNull(source.load(site, false).forecast)
    }
}
