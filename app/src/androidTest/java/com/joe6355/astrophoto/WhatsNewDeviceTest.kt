package com.joe6355.astrophoto

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso.pressBack
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class WhatsNewDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()

    @Test fun onlyReturningUsersSeeThisReleaseOnce() {
        val prefix = "highlights-${UUID.randomUUID()}-"
        val files = mutableSetOf<String>()
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                files += prefix + name
                return super.getSharedPreferences(prefix + name, mode)
            }
        }
        try {
            val store = CameraSettingsStore(context)
            assertFalse(store.hasPendingWhatsNew())
            store.setOnboardingSeen(true)
            assertFalse(CameraSettingsStore(context).hasPendingWhatsNew())

            // Existing installs through 0.10.21 have only the onboarding flag.
            val prefs = context.getSharedPreferences("astrophoto_camera_settings", Context.MODE_PRIVATE)
            prefs.edit().clear().putBoolean("onboarding_seen", true).putInt("iso", 800).apply()
            assertTrue(store.hasPendingWhatsNew())
            // 0.10.25 already showed revision 33.
            prefs.edit().putInt("whats_new_seen", 33).apply()
            assertTrue(store.hasPendingWhatsNew())
            store.markWhatsNewSeen()
            assertFalse(CameraSettingsStore(context).hasPendingWhatsNew())
            assertTrue(store.load().iso == 800)
        } finally {
            files.forEach { context.deleteSharedPreferences(it) }
        }
    }

    @Test fun firstRunKeepsThreeShortStepsAndCanFinish() {
        var finished = false
        compose.setContent { AstroPhotoTheme { OnboardingDialog { finished = true } } }
        for ((index, title) in listOf("Выберите цель", "Снимите серию", "Откройте альбом").withIndex()) {
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText("${index + 1} из 3").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(if (index == 2) "Готово" else "Дальше").performClick()
        }
        compose.runOnIdle { assertTrue(finished) }
    }

    private fun openSheet() {
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            AstroPhotoTheme { if (open) WhatsNewSheet { open = false } }
        }
        compose.onNodeWithText("Что нового в ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
    }

    @Test fun featuresAndDismissButtonAreReachable() {
        openSheet()
        for (title in listOf("Карта засветки", "Звёздные треки", "Моя коллекция")) {
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Понятно").performScrollTo().performClick()
        compose.onNodeWithText("Понятно").assertDoesNotExist()
    }

    @Test fun closeIconDismissesSheet() {
        openSheet()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithText("Понятно").assertDoesNotExist()
    }

    @Test fun backDismissesSheet() {
        openSheet()
        pressBack()
        compose.onNodeWithText("Понятно").assertDoesNotExist()
    }
}
