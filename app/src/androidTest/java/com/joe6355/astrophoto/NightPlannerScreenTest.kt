package com.joe6355.astrophoto

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NightPlannerScreenTest {
    @get:Rule(order = 0) val timeout = org.junit.rules.Timeout.seconds(100)
    @get:Rule(order = 1) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<AstroUiTestActivity>()

    private val preferences by lazy {
        InstrumentationRegistry.getInstrumentation().context.getSharedPreferences("planner_picker_ui_test", Context.MODE_PRIVATE)
    }

    @org.junit.Before fun clearTestPlace() { preferences.edit().clear().commit() }

    @Test fun namedCityTargetsAndSeriesReachTheCameraAction() {
        val store = PlannerPlaceStore(preferences)
        var delivered: PlannedSeries? = null
        compose.setContent {
            AstroPhotoTheme {
                NightPlannerScreen(SavedCameraSettings(), store, onBack = {}, onOpenCamera = { delivered = it })
            }
        }
        compose.onNodeWithText("Моё местоположение").assertIsDisplayed()
        compose.onNodeWithText("Широта от −90 до 90").assertDoesNotExist()
        compose.onNodeWithText("Найти город").performTextReplacement("Sydney")
        compose.waitUntil(25_000) { compose.onAllNodesWithText("Сидней").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Сидней").onFirst().performClick()
        compose.onNodeWithText("Сидней", substring = true).assertExists()
        compose.runOnIdle { assertEquals("Australia/Sydney", store.savedPlace()?.zone?.id) }
        compose.onNodeWithText("Галактика Андромеды").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("planner-frames").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("planner-exposure").performScrollTo().performTextReplacement("0,5")
        compose.onNodeWithTag("planner-frames").performScrollTo().performTextReplacement("0")
        compose.onNodeWithTag("planner-open-camera").assertIsNotEnabled()
        compose.onNodeWithTag("planner-frames").performTextReplacement("4")
        compose.onNodeWithTag("planner-open-camera").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(PlannedSeries(500_000_000L, 4, 0, 0), delivered) }
    }

    @Test fun savedCityOpensDirectlyAndManualEntryIsOptional() {
        val store = PlannerPlaceStore(preferences)
        store.select(plannerCities.first(), false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(SavedCameraSettings(), store, {}, {}) } }
        compose.onNodeWithText("Сменить место", substring = true).performClick()
        compose.onNodeWithText("Указать координаты вручную").performScrollTo().performClick()
        compose.onNodeWithText("Широта от −90 до 90").performTextReplacement("-33,87")
        compose.onNodeWithText("Долгота от −180 до 180").performTextReplacement("151.21")
        compose.onNodeWithText("Часовой пояс").performTextReplacement("Australia/Sydney")
        compose.onNodeWithText("Выбрать точку").performClick()
        compose.onNodeWithText("Своя точка", substring = true).assertExists()
        compose.runOnIdle {
            assertEquals("Australia/Sydney", store.savedPlace()?.zone?.id)
            store.select(plannerCities.first(), true)
            assertEquals(mapOf("device" to true), preferences.all)
        }
    }

    @Test fun finderUsesCurrentSkyAndReturnsToTheChosenPlan() {
        val store = PlannerPlaceStore(preferences)
        val pole = customPlannerPlace("89.9", "0", "UTC")!!
        store.select(pole, false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(SavedCameraSettings(), store, {}, {}) } }
        val tomorrow = firstPlannerNight(java.time.Instant.now(), pole).plusDays(1)
        val label = tomorrow.format(java.time.format.DateTimeFormatter.ofPattern("EEE, d.MM", java.util.Locale.forLanguageTag("ru")))
        compose.onNodeWithText(label).performClick()
        compose.onNodeWithText("Найти на небе").performClick()
        compose.onNodeWithText("сейчас", substring = true).assertExists()
        compose.onNodeWithTag("finder-direction").assertExists()
        compose.onNodeWithTag("finder-open-camera").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Ночь $label", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ночь $label", substring = true).assertExists()
    }

    @Test fun targetBelowHorizonHasNoMisleadingAimingPrompt() {
        val store = PlannerPlaceStore(preferences)
        store.select(customPlannerPlace("-89.9", "0", "UTC")!!, false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(SavedCameraSettings(), store, {}, {}) } }
        compose.onNodeWithText("Найти на небе").performClick()
        compose.onNodeWithText("Цель сейчас под горизонтом").assertExists()
        compose.onNodeWithTag("finder-open-camera").assertDoesNotExist()
    }
}
