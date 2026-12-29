package com.joe6355.astrophoto

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val OBSERVING_CHANNEL = "sky_observations"
internal const val OPEN_OBSERVING_PLAN = "com.joe6355.astrophoto.OPEN_OBSERVING_PLAN"
private const val WAKE = "com.joe6355.astrophoto.SKY_REMINDER"
private const val TAG = "SkyReminders"

internal enum class ReminderResult { OK, EXPIRED, BLOCKED, FAILED }

internal object SkyReminders {
    private val lock = Mutex()
    private val queue = MutableStateFlow<List<SkyReminder>>(emptyList())
    val reminders = queue.asStateFlow()

    fun enabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(OBSERVING_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(OBSERVING_CHANNEL, "Наблюдения", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Метеорные потоки и выбранное время съёмки"
            })
    }

    suspend fun refresh(context: Context) = change(context, null, null)
    suspend fun save(context: Context, item: SkyReminder) = change(context, item, item.key)
    suspend fun cancel(context: Context, key: String) = change(context, null, key)

    private suspend fun change(context: Context, item: SkyReminder?, remove: String?) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val now = Instant.now()
                val storage = ReminderFile(File(context.noBackupFilesDir, "sky-reminders.json"))
                val old = storage.read()
                if (item != null) {
                    if (item.minutes !in item.observation.availableLeads(now)) return@withLock ReminderResult.EXPIRED
                    channel(context)
                    if (!enabled(context)) return@withLock ReminderResult.BLOCKED
                }
                val all = old.filterNot { it.key == remove } + listOfNotNull(item)
                val batch = pendingReminders(all, now)
                val future = batch.upcoming
                if (old != future) storage.write(future)
                try {
                    arm(context, future.firstOrNull())
                } catch (e: RuntimeException) {
                    // A failed alarm change must not leave the editor showing an unscheduled item.
                    if (old != future) storage.write(old)
                    throw e
                }
                queue.value = future
                if (batch.due.isNotEmpty() && enabled(context)) {
                    channel(context)
                    for (reminder in batch.due) show(context, reminder)
                }
                ReminderResult.OK
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Cannot update local reminders", error)
                ReminderResult.FAILED
            }
        }
    }

    /** One explicit, inexact alarm for all observations. Does not require exact-alarm access. */
    private fun arm(context: Context, first: SkyReminder?) {
        val intent = Intent(context, SkyReminderReceiver::class.java).setAction(WAKE)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or
            (if (first == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT)) ?: return
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (first == null) alarms.cancel(pending)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first.trigger.toEpochMilli(), pending)
    }

    @SuppressLint("MissingPermission") // enabled() checks the runtime, app and channel permissions.
    private fun show(context: Context, reminder: SkyReminder) {
        val observation = reminder.observation
        val left = observation.at.toEpochMilli() - System.currentTimeMillis()
        if (left <= 0 || !enabled(context)) return
        val open = Intent(context, MainActivity::class.java).setAction(OPEN_OBSERVING_PLAN)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (observation.shower) "Метеоры · ${observation.title}" else "Съёмка · ${observation.title}"
        val text = "${observation.localTime} · ${observation.location}"
        val details = "$text (${observation.zone.id})\nПеред выездом проверьте облачность."
        val notification = NotificationCompat.Builder(context, OBSERVING_CHANNEL)
            .setSmallIcon(R.drawable.ic_observation_bell)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setContentIntent(content).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setTimeoutAfter(left)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(reminder.key, 410, notification)
    }
}

class SkyReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WAKE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { SkyReminders.refresh(context.applicationContext) }
            finally { result.finish() }
        }
    }
}
