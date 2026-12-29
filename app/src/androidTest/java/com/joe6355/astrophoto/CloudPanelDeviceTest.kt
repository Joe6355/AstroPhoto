package com.joe6355.astrophoto

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.pressBack
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CloudPanelDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @OptIn(ExperimentalTestApi::class)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>(StandardTestDispatcher())
    private val now = Instant.parse("2026-12-29T13:00:00Z")
    private val span = NightInterval(now, now.plusSeconds(12 * 3600))
    private val night = PlannerNight(LocalDate.parse("2026-12-29"), span, listOf(span), listOf(span),
        listOf(span), listOf(NightInterval(now.plusSeconds(3600), now.plusSeconds(6 * 3600))), PlannerTiming.DARK_SKY)
    private val forecast = CloudForecast(now, (0..10).map {
        CloudSample(now.plusSeconds(it.toLong() * 3600), listOf(1, 84, 66, 27, 12, 21, 0, 4, 33, 75, 96)[it])
    })

    private fun open(place: State<PlannerPlace>, source: CloudSource) {
        compose.setContent {
            AstroPhotoTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    CloudPanel(place.value, now, source, listOf(night)) { _, data, clouds ->
                        ForecastNightRow("вт, 29 дек.", place.value.zone, data, clouds, now)
                    }
                }
            }
        }
        compose.onNodeWithTag("cloud-panel").assertIsEnabled()
    }

    @Test fun noSilentRequestConfirmedLoadSiteChangeAndHourlyDetails() {
        val place = mutableStateOf(plannerCities.first())
        var requests = 0
        open(place) { _, update ->
            if (update) {
                requests++
                CloudState(forecast, now.plusSeconds(10800))
            } else CloudState()
        }
        compose.onNodeWithTag("cloud-panel").performClick()
        compose.onNodeWithText("MET Norway получит", substring = true).assertExists()
        pressBack()
        compose.runOnIdle { assertEquals(0, requests) }
        compose.onNodeWithTag("cloud-panel").performClick()
        compose.onNodeWithTag("cloud-fetch").performScrollTo().performClick()
        compose.onNodeWithText("22:00 · 12 %").assertExists()
        compose.onNodeWithTag("night-2026-12-29").performClick()
        compose.onNodeWithText("12 %", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("00:00", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        saveSkyScreen("cloud-hours")
        pressBack()
        compose.onNodeWithTag("cloud-panel").performClick()
        compose.onNodeWithTag("cloud-fetch").assertDoesNotExist()
        compose.onNodeWithText("Обновить можно после", substring = true).assertExists()
        pressBack()
        compose.runOnIdle { place.value = plannerCities[1] }
        compose.onNodeWithText("22:00 · 12 %").assertDoesNotExist()
        compose.onNodeWithText("Показать облачность").assertExists()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun unavailableWeatherPreservesLocalHoursAndCanRetry() {
        open(mutableStateOf(plannerCities.first())) { _, update -> CloudState(failed = update) }
        compose.onNodeWithTag("cloud-panel").performClick()
        compose.onNodeWithTag("cloud-fetch").performScrollTo().performClick()
        compose.onNodeWithText("Прогноз недоступен").assertExists()
        compose.onNodeWithText("19:00 – 00:00").assertExists()
        compose.onNodeWithTag("cloud-panel").performClick()
        compose.onNodeWithTag("cloud-fetch").assertIsEnabled()
    }

    @Test fun siteAndDeviceClocksShowTheirOwnDatesAndCollapseWhenEqual() {
        val here = ZoneId.of("Europe/Moscow")
        val abroad = ZoneId.of("America/New_York")
        val instant = Instant.parse("2026-12-31T23:11:00Z")
        val label = plannerClockText(instant, here, abroad)
        assertTrue(label, label.contains("1 янв") && label.contains("02:11"))
        assertTrue(label, label.substringAfter("На телефоне").contains("31 дек"))
        assertTrue(label, label.contains("18:11"))
        assertFalse(plannerClockText(instant, here, here).contains("На телефоне"))
    }

    @Test fun endedWindowIsDifferentFromMissingWeather() {
        val finished = night.copy(windows = listOf(NightInterval(now.minusSeconds(1800), now)))
        compose.setContent {
            AstroPhotoTheme { ForecastNightRow("пн, 28–29 дек.", plannerCities.first().zone,
                finished, NightClouds(emptyList(), null, null), now) }
        }
        compose.onNodeWithText("Окно прошло").assertIsDisplayed()
        compose.onNodeWithText("Нет данных").assertDoesNotExist()
    }

    @Test fun sameNightHasTwoDatesEvenOnNewYearsEve() {
        val ordinary = nightLabel(LocalDate.of(2026, 12, 25))
        assertTrue(ordinary, ordinary.contains("25–26 дек"))
        val boundary = nightLabel(LocalDate.of(2026, 12, 31))
        assertTrue(boundary, boundary.contains("31 дек"))
        assertTrue(boundary, boundary.contains("1 янв"))
    }

    @Test fun overcastMinimumIsNotPresentedAsARecommendedHour() {
        val covered = CloudForecast(now, listOf(CloudSample(now.plusSeconds(7200), 84)))
        open(mutableStateOf(plannerCities.first())) { _, _ -> CloudState(covered) }
        compose.onNodeWithText("От 84 %").assertExists()
        compose.onNodeWithText("Мало облаков", substring = true).assertDoesNotExist()
        compose.onNodeWithText("20:00 · 84 %").assertDoesNotExist()
        compose.onNodeWithTag("night-2026-12-29").performClick()
        compose.onNodeWithText("20:00").assertExists()
    }

    @Test fun actualPlannerAndRepeatedClockHour() {
        val zone = ZoneId.of("Europe/Berlin")
        assertNotEquals(forecastClock(Instant.parse("2026-10-25T00:30:00Z"), zone),
            forecastClock(Instant.parse("2026-10-25T01:30:00Z"), zone))
        val data = CloudForecast(now, (0..168).map {
            CloudSample(now.plusSeconds(it * 3600L), (it * 17 + 27) % 101)
        })
        val source = CloudSource { _, _ -> CloudState(data) }
        compose.setContent {
            AstroPhotoTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    NightForecast(plannerCities.first(), PlannerTarget.PLEIADES, now, source) { }
                }
            }
        }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("night-2027-01-04").fetchSemanticsNodes().isNotEmpty()
        }
        saveSkyScreen("cloud-week")
        compose.onNodeWithTag("night-2027-01-04").performScrollTo().assertIsDisplayed()
    }
}
