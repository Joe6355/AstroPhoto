package com.joe6355.astrophoto

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NightPlannerScreenTest {
    @get:Rule(order = 0) val timeout = org.junit.rules.Timeout.seconds(100)
    @get:Rule(order = 1) val foreground = AstroUiForegroundRule()
    // Queue IO completions on the Compose clock so they cannot resume inside the first layout.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule(order = 2) val compose = createAndroidComposeRule<AstroUiTestActivity>(StandardTestDispatcher())

    private val preferences by lazy {
        InstrumentationRegistry.getInstrumentation().context.getSharedPreferences("planner_picker_ui_test", Context.MODE_PRIVATE)
    }
    private val store by lazy { PlannerPlaceStore(preferences) }
    @Before fun clearTestPlace() { preferences.edit().clear().commit() }

    private fun openWith(place: PlannerPlace, granted: Boolean = false, permission: () -> Unit = {}, capture: (SkyGuide) -> Unit = {}) {
        store.select(place, false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(store, granted, permission, {}, capture) } }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("Над горизонтом · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun offlineCityAndPhoneClockNeedNoSeriesOrTimeInputs() {
        openWith(plannerCities.first())
        compose.onNodeWithTag("planner-place").performClick()
        compose.onNodeWithText("Найти город").performTextReplacement("Sydney")
        compose.waitUntil(25_000) { compose.onAllNodesWithText("Сидней").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Сидней").performClick()
        compose.onNodeWithTag("planner-place").assertTextContains("Сидней")
        assertEquals("Australia/Sydney", store.manualOverride()?.zone?.id)
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val now = LocalTime.now()
        val clockNode = compose.onNodeWithTag("planner-clock", useUnmergedTree = true)
        clockNode.assert(hasText(now.format(clock), substring = true) or hasText(now.minusMinutes(1).format(clock), substring = true))
        compose.onNodeWithText("Параметры серии").assertDoesNotExist()
        compose.onNodeWithText("Начало серии").assertDoesNotExist()
        compose.onNodeWithContentDescription("Время начала серии").assertDoesNotExist()
        compose.onNodeWithText("Прогноз на 7 ночей").performScrollTo().performClick()
        compose.onNodeWithText("Безлунные окна").assertExists()
    }

    @Test fun manualCoordinatesUseDeviceZoneAndRemainSelected() {
        openWith(plannerCities.first())
        compose.onNodeWithTag("planner-place").performClick()
        compose.onNodeWithText("Указать координаты вручную").performScrollTo().performClick()
        compose.onNodeWithText("Широта от −90 до 90").performTextReplacement("-33,87")
        compose.onNodeWithText("Долгота от −180 до 180").performTextReplacement("151.21")
        compose.onNodeWithText("Часовой пояс").assertDoesNotExist()
        compose.onNodeWithText("Выбрать точку").performClick()
        compose.onNodeWithText("Своя точка", substring = true).assertExists()
        assertEquals(ZoneId.systemDefault(), store.manualOverride()?.zone)
        assertEquals(-33.87, store.manualOverride()!!.latitude, .00001)
    }

    @Test fun tappingTargetOpensFinderAndPermissionFallback() {
        var requested = false
        var cameraGuide: SkyGuide? = null
        val place = customPlannerPlace("89.9", "0", "UTC")!!
        openWith(place, permission = { requested = true }, capture = { cameraGuide = it })
        compose.onNodeWithText("Плеяды").performClick()
        compose.onNodeWithText("сейчас", substring = true).assertExists()
        compose.onNodeWithTag("finder-feed").assertTextContains("без доступа", substring = true)
        compose.onNodeWithTag("finder-preview").assertDoesNotExist()
        compose.onNodeWithText("Включить камеру").performScrollTo().performClick()
        compose.onNodeWithText("К съёмке").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(requested)
            assertEquals(SkyGuide(place, PlannerTarget.PLEIADES), cameraGuide)
        }
    }

    @Test fun belowHorizonDoesNotAcquireCamera() {
        openWith(customPlannerPlace("-89.9", "0", "UTC")!!, granted = true)
        compose.onNodeWithText("Плеяды").assertDoesNotExist()
        compose.onNodeWithText("Под горизонтом · ", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Плеяды").performScrollTo().performClick()
        compose.onNodeWithText("Цель сейчас под горизонтом").assertExists()
        compose.onNodeWithTag("finder-preview").assertDoesNotExist()
        compose.onNodeWithText("Выбрать другой объект").performClick()
        compose.onNodeWithText("Под горизонтом · ", substring = true).assertIsSelected()
        compose.onNodeWithText("Над горизонтом · ", substring = true).performClick().assertIsSelected()
        compose.onNodeWithTag("planner-target-PLEIADES").assertDoesNotExist()
    }

    @Test fun forecastOffersTheExpandedCatalogueAndShowsTheMoonsOwnWindows() {
        openWith(plannerCities.first())
        compose.onNodeWithText("Прогноз на 7 ночей").performClick()
        compose.onNodeWithText("Плеяды ▾").performClick()
        compose.onNodeWithTag("forecast-target-MOON").performClick()
        compose.onNodeWithText("Луна над горизонтом").assertExists()
        compose.onNodeWithText("Безлунные окна").assertDoesNotExist()
        compose.onNodeWithText("Луна ▾").performClick()
        compose.onNodeWithTag("forecast-target-SIRIUS").performScrollTo().performClick()
        compose.onNodeWithText("Безлунные окна").assertExists()
    }

    @Test fun manualSkyMapOpensGuidanceWithoutCameraPermission() {
        openWith(customPlannerPlace("35", "0", "UTC")!!)
        compose.onNodeWithText("Карта неба").performClick()
        compose.onNodeWithContentDescription("Карта за телефоном").performClick()
        compose.onNodeWithTag("live-sky-map").assertIsDisplayed()
        // Leaving live tracking keeps the current sensor heading, which varies by device.
        compose.onNodeWithText("На север").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("map-target-POLARIS").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("map-target-POLARIS").assertIsDisplayed().performClick()
        compose.onNodeWithTag("finder-feed").assertTextContains("без доступа", substring = true)
        compose.onNode(hasText("Полярная звезда") and !hasClickAction()).assertIsDisplayed()
    }

    @Test fun targetPhotoTrayKeepsGuidanceAndCaptureVisibleWithoutCameraPermission() {
        openWith(customPlannerPlace("89.9", "0", "UTC")!!)
        compose.onNodeWithTag("planner-target-PLEIADES").performScrollTo().performClick()
        compose.onNodeWithTag("finder-photo-tray").performClick()
        compose.onNodeWithTag("finder-photo-tray").assert(hasStateDescription("Развёрнуто"))
        compose.onNodeWithTag("finder-reticle").assertIsDisplayed()
        compose.onNodeWithText("К съёмке").assertIsDisplayed()
        compose.onNode(hasText("Назад") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithTag("finder-feed").assertIsDisplayed()
        compose.onNodeWithTag("finder-photo-tray").assert(hasStateDescription("Свёрнуто"))
        compose.onNode(hasText("Плеяды") and hasAnyAncestor(isDialog()) and !hasClickAction()).assertIsDisplayed()
    }

    @Test fun oldCityIsAvailableAsFallbackAndGpsNeverSavesCoordinates() {
        preferences.edit().putBoolean("device", false).putString("name", "Москва").putString("latitude", "55.75")
            .putString("longitude", "37.62").putString("zone", "Europe/Moscow").commit()
        assertNull(store.manualOverride())
        assertEquals("Москва", store.savedPlace()?.name)
        store.recordPermission(granted = true)
        store.select(plannerCities.first(), true)
        assertNull(store.savedPlace())
        assertNull(store.manualOverride())
        assertEquals(setOf("manualOverride"), preferences.all.keys)
    }

    @Test fun reminderWithoutStoredCoordinatesAllowsCitySelectionWithoutAutoLocating() {
        store.select(plannerCities.first(), true)
        compose.setContent {
            AstroPhotoTheme { NightPlannerScreen(store, false, { fail("Unexpected camera request") },
                {}, {}, fromReminder = true) }
        }
        compose.onNodeWithText("Моё местоположение").assertIsEnabled()
        compose.onNodeWithText("Москва").performClick()
        compose.onNodeWithTag("planner-place").assertTextContains("Москва")
        assertFalse(store.permissionDenied)
    }

    @Test fun expiredOneTimeGrantCanPromptAgainAndExplicitDenialIsRemembered() {
        preferences.edit().putBoolean("asked", true).putBoolean("manualOverride", false).commit()
        assertFalse(store.permissionDenied)
        store.recordPermission(granted = false)
        assertTrue(store.permissionDenied)
        store.recordPermission(granted = true)
        assertFalse(store.permissionDenied)
    }
}
