package com.joe6355.astrophoto

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SkyAlarmDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun item(key: String, delaySeconds: Long = 3600): SkyReminder {
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 1800000 + 1000 * delaySeconds)
        return SkyReminder(Observation(key, "Геминиды", "Москва", ZoneId.of("Europe/Moscow"), at, true), 30)
    }

    @Test fun privateFileRoundTripAndInvalidEntryIsolation() {
        val file = File.createTempFile("test-reminders-", ".json", context.cacheDir)
        try {
            val a = item("shower")
            val b = item("night").let { it.copy(observation = it.observation.copy(shower = false)) }
            val store = ReminderFile(file)
            store.write(listOf(a, b))
            assertEquals(listOf(a, b), ReminderFile(file).read())
            val data = file.readText()
            assertFalse(data.contains("latitude"))
            assertFalse(data.contains("longitude"))
            file.writeText("[{},null," + data.drop(1))
            assertEquals(listOf(a, b), store.read())
            store.write(emptyList())
            assertTrue(store.read().isEmpty())
        } finally { file.delete() }
    }

    // Only on a dedicated QA emulator. Never alter another user's alerts in ordinary test runs.
    private suspend fun requireEmptyTestQueue() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("alarmSmoke") != null)
        assumeTrue(android.os.Build.FINGERPRINT.contains("generic") ||
            android.os.Build.MODEL.contains("Android SDK"))
        val file = File(context.noBackupFilesDir, "sky-reminders.json")
        assumeTrue(!file.exists() || ReminderFile(file).read().isEmpty())
        assertEquals(ReminderResult.OK, SkyReminders.refresh(context))
    }

    /** Set a short alarm, then let instrumentation exit so System UI can cold-start the actual app. */
    @Test fun isolatedNotificationTapProbe() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("alarmSmoke") == "tap")
        requireEmptyTestQueue()
        assertTrue(SkyReminders.enabled(context))
        assertEquals(ReminderResult.OK, SkyReminders.save(context, item("smoke-tap", 15)))
    }

    @Test fun deniedPermissionCannotCreateAnAlarm() = runBlocking {
        requireEmptyTestQueue()
        assumeTrue(InstrumentationRegistry.getArguments().getString("alarmSmoke") == "denied")
        assertFalse(SkyReminders.enabled(context))
        assertEquals(ReminderResult.BLOCKED, SkyReminders.save(context, item("denied")))
        assertTrue(SkyReminders.reminders.value.isEmpty())
    }

    @Test fun deliversAnActualLocalNotificationAndKeepsLaterAlarm() = runBlocking {
        requireEmptyTestQueue()
        assumeTrue(InstrumentationRegistry.getArguments().getString("alarmSmoke") == "enabled")
        assertTrue(SkyReminders.enabled(context))
        val manager = context.getSystemService(NotificationManager::class.java)
        val later = item("smoke-later")
        val key = "smoke-now"
        try {
            assertEquals(ReminderResult.OK, SkyReminders.save(context, later))
            assertEquals(ReminderResult.OK, SkyReminders.save(context, later.copy(minutes = 60)))
            assertEquals(listOf(later.copy(minutes = 60)), SkyReminders.reminders.value)
            val soon = item(key, 9)
            assertEquals(ReminderResult.OK, SkyReminders.save(context, soon))
            assertEquals(ReminderResult.OK, SkyReminders.refresh(context))
            assertEquals(2, SkyReminders.reminders.value.size)
            val notification = withTimeout(100_000L) {
                while (manager.activeNotifications.none { it.tag == key }) delay(300)
                manager.activeNotifications.single { it.tag == key }
            }
            assertTrue(notification.postTime >= soon.trigger.toEpochMilli())
            assertEquals(OBSERVING_CHANNEL, notification.notification.channelId)
            val extras = notification.notification.extras
            assertTrue(extras.getString(Notification.EXTRA_TITLE).orEmpty().contains("Геминиды"))
            assertTrue(extras.getString(Notification.EXTRA_TEXT).orEmpty().contains(soon.observation.localTime))
            assertNotNull(notification.notification.contentIntent)
            assertEquals(listOf(later.copy(minutes = 60)), SkyReminders.reminders.value)
            assertEquals(ReminderResult.OK, SkyReminders.cancel(context, later.key))
            assertTrue(SkyReminders.reminders.value.isEmpty())
        } finally {
            manager.cancel(key, 410)
            SkyReminders.cancel(context, key)
            SkyReminders.cancel(context, later.key)
        }
    }
}
