package com.joe6355.astrophoto

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ReminderUiDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @OptIn(ExperimentalTestApi::class)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>(StandardTestDispatcher())
    private val city = plannerCities[1]
    private val nextYear = LocalDate.now(city.zone).year + 1
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val mode get() = InstrumentationRegistry.getArguments().getString("alarmSmoke")

    private fun isolatedQueue() {
        assumeTrue(mode != null && (Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("Android SDK")))
        val file = File(compose.activity.noBackupFilesDir, "sky-reminders.json")
        assumeTrue(!file.exists() || ReminderFile(file).read().isEmpty())
    }

    /** Run only on a dedicated emulator, once before reboot and once after checking dumpsys alarm. */
    @Test fun isolatedRebootProbe() = runBlocking {
        assumeTrue(mode == "boot")
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("Android SDK"))
        val context = compose.activity.applicationContext
        val file = File(context.noBackupFilesDir, "sky-reminders.json")
        val stored = ReminderFile(file).read()
        val key = "test-reboot-astrophoto"
        if (stored.isEmpty()) {
            val probe = Observation(key, "Геминиды", city.name, city.zone,
                java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 86400000L), true)
            assertEquals(ReminderResult.OK, SkyReminders.save(context, SkyReminder(probe, 60)))
            assertEquals(key, ReminderFile(file).read().single().key)
            android.util.Log.i("AstroBootTest", "probe prepared")
        } else {
            assertEquals(key, stored.single().key)
            assertEquals(ReminderResult.OK, SkyReminders.cancel(context, key))
            assertTrue(ReminderFile(file).read().isEmpty())
            android.util.Log.i("AstroBootTest", "probe removed")
        }
        Unit
    }

    private fun calendar(): Observation {
        val month = YearMonth.of(nextYear, 1)
        val meteor = requireNotNull(skyEvents(city, month).single { it.title == "Квадрантиды" }.showerObservation(city))
        compose.setContent {
            AstroPhotoTheme { SkyCalendarScreen(city, month.atDay(1), rememberReminderController()) { } }
        }
        compose.waitUntil(40_000) {
            compose.onAllNodesWithTag("event-SHOWER").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("remind-${meteor.key}"))
        compose.onNodeWithTag("remind-${meteor.key}").performClick()
        compose.onNodeWithText("Наблюдать · ${meteor.localTime}").assertExists()
        return meteor
    }

    private fun permission(allow: Boolean) {
        val button = if (allow) "permission_allow_button" else "permission_deny_button"
        compose.waitUntil(20_000) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            val pkg = root?.packageName?.toString()
            if (pkg != "com.android.permissioncontroller" && pkg != "com.google.android.permissioncontroller") false
            else root.findAccessibilityNodeInfosByViewId("$pkg:id/$button").firstOrNull()
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    @Test fun meteorPermissionAndEditor() {
        isolatedQueue()
        assumeTrue(mode == "allow" || mode == "deny")
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        assertFalse(SkyReminders.enabled(compose.activity))
        val meteor = calendar()
        try {
            compose.onNodeWithTag("lead-1440").performScrollTo().performClick()
            compose.onNodeWithText("Уведомление · ${SkyReminder(meteor, 1440).localTime}").assertExists()
            saveSkyScreen("remind-meteor")
            compose.onNodeWithTag("save-reminder").performScrollTo().performClick()
            permission(mode == "allow")
            if (mode == "deny") {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("notification-settings").fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue(SkyReminders.reminders.value.isEmpty())
                return
            }
            compose.waitUntil(15_000) { SkyReminders.reminders.value.isNotEmpty() }
            assertEquals(listOf(SkyReminder(meteor, 1440)), SkyReminders.reminders.value)
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("save-reminder").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("remind-${meteor.key}").performClick()
            compose.onNodeWithTag("cancel-reminder").performScrollTo().performClick()
            compose.waitUntil(15_000) { SkyReminders.reminders.value.isEmpty() }
        } finally { runBlocking { SkyReminders.cancel(compose.activity, meteor.key) } }
    }

    @Test fun chosenNightCanBeEditedFromTheListAndCancelled() {
        isolatedQueue()
        assumeTrue(mode == "enabled")
        val date = LocalDate.of(nextYear, 12, 24)
        val start = date.atTime(12, 0).atZone(city.zone).toInstant()
        val data = CloudForecast(start, (0..168).map { CloudSample(start.plusSeconds(it * 3600L), (it * 17 + 27) % 101) })
        val target = PlannerTarget.PLEIADES
        val opportunity = (0..6).map { calculatePlannerNight(date.plusDays(it.toLong()), city, target) }
            .first { data.forNight(it, start).recommended != null }
        val night = requireNotNull(opportunity.observationFor(city, target, data.forNight(opportunity, start), start))
        val source = CloudSource { _, _ -> CloudState(data) }
        compose.setContent {
            AstroPhotoTheme {
                val reminders = rememberReminderController()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ReminderBell(reminders)
                    NightForecast(city, target, start, source, reminders) { }
                }
            }
        }
        try {
            val tag = "remind-${night.key}"
            compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tag).performScrollTo().performClick()
            compose.onNodeWithText("Снимать · ${night.localTime}").assertExists()
            compose.onNodeWithTag("lead-120").performScrollTo().performClick()
            saveSkyScreen("remind-night")
            compose.onNodeWithTag("save-reminder").performScrollTo().performClick()
            compose.waitUntil(15_000) { SkyReminders.reminders.value == listOf(SkyReminder(night, 120)) }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("save-reminder").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag(tag).assert(hasContentDescription("Изменить напоминание", substring = true))
            compose.waitForIdle()
            saveSkyScreen("remind-week")
            fun selectSaved() {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("save-reminder").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("all-reminders").performScrollTo().performClick()
                compose.onNodeWithTag("saved-${night.key}").performClick()
            }
            selectSaved()
            compose.onNodeWithTag("lead-60").performScrollTo().performClick()
            compose.onNodeWithTag("save-reminder").performScrollTo().performClick()
            compose.waitUntil(15_000) { SkyReminders.reminders.value == listOf(SkyReminder(night, 60)) }
            selectSaved()
            compose.onNodeWithTag("cancel-reminder").performScrollTo().performClick()
            compose.waitUntil(15_000) { SkyReminders.reminders.value.isEmpty() }
        } finally { runBlocking { SkyReminders.cancel(compose.activity, night.key) } }
    }
}
