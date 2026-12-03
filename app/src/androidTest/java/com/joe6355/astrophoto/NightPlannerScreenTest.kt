package com.joe6355.astrophoto

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NightPlannerScreenTest {
    @get:Rule(order = 0) val timeout = org.junit.rules.Timeout.seconds(100)
    @get:Rule(order = 1) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<AstroUiTestActivity>()

    @Test fun customLocationTargetsAndSeriesReachTheCameraAction() {
        var delivered: PlannedSeries? = null
        compose.setContent {
            AstroPhotoTheme {
                NightPlannerScreen(SavedCameraSettings(), onBack = {}, onOpenCamera = { delivered = it })
            }
        }
        compose.onNodeWithText("Екатеринбург", substring = true).performClick()
        compose.onNodeWithText("Широта от −90 до 90").performTextReplacement("-33,87")
        compose.onNodeWithText("Долгота от −180 до 180").performTextReplacement("151.21")
        compose.onNodeWithText("Часовой пояс").performTextReplacement("Australia/Sydney")
        compose.onNodeWithText("Выбрать точку").performClick()
        compose.onNodeWithText("Australia/Sydney", substring = true).assertExists()
        compose.onNodeWithText("Галактика Андромеды").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("planner-frames").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("planner-exposure").performScrollTo().performTextReplacement("0,5")
        compose.onNodeWithTag("planner-frames").performScrollTo().performTextReplacement("0")
        compose.onNodeWithTag("planner-open-camera").assertIsNotEnabled()
        compose.onNodeWithTag("planner-frames").performTextReplacement("4")
        compose.onNodeWithTag("planner-open-camera").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(PlannedSeries(500_000_000L, 4, 0, 0), delivered) }
    }
}
