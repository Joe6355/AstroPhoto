package com.joe6355.astrophoto

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.*
import java.time.Instant
import kotlinx.coroutines.launch

internal class ReminderController(reminders: State<List<SkyReminder>>) {
    var editing by mutableStateOf<Observation?>(null)
    var listing by mutableStateOf(false)
    val items by reminders
    fun close() {
        editing = null
        listing = false
    }
}

@Composable
internal fun rememberReminderController(): ReminderController {
    val context = LocalContext.current
    val owner = context.findComponentActivity()
    val state = SkyReminders.reminders.collectAsState()
    val controller = remember { ReminderController(state) }
    val entries = state.value
    var enabled by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(owner) {
        owner?.lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            enabled = SkyReminders.enabled(context)
            failure = SkyReminders.refresh(context.applicationContext) == ReminderResult.FAILED
        }
    }
    val edit = controller.editing
    if (edit != null) {
        val existing = entries.firstOrNull { it.key == edit.key }
        key(edit) {
            ReminderEditor(edit, existing, enabled, { enabled = it }, controller::close)
        }
    } else if (controller.listing) {
        SessionAlbumSheet("Напоминания", controller::close) {
            if (failure) Text("Не удалось прочитать напоминания", color = MaterialTheme.colorScheme.error)
            else if (entries.isEmpty()) Text("Нажмите колокольчик у ночи в прогнозе или у метеорного потока в календаре.")
            else {
                if (!enabled) NotificationSettings()
                entries.forEach { reminder ->
                    val event = reminder.observation
                    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button) { controller.editing = event }
                        .testTag("saved-${event.key}").padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
                            Text("Напомнить · ${reminder.localTime}", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            Text("${event.location} · ${event.zone.id} · ${event.at.atZone(event.zone).year}", style = MaterialTheme.typography.bodySmall)
                        }
                        AstroChevron()
                    }
                }
            }
        }
    }
    return controller
}

@Composable
internal fun ReminderBell(controller: ReminderController, observation: Observation? = null) {
    val active = if (observation == null) controller.items.isNotEmpty()
        else controller.items.any { it.key == observation.key }
    if (observation != null && !active && observation.availableLeads(Instant.now()).isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val label = when {
        observation == null -> "Напоминания"
        active -> "Изменить напоминание"
        else -> "Напомнить"
    }
    val tag = if (observation == null) "all-reminders" else "remind-${observation.key}"
    IconButton(onClick = {
        if (observation == null) controller.listing = true else controller.editing = observation
    }, modifier = Modifier.testTag(tag)) {
        Box(Modifier.size(36.dp).background(
            if (active) colors.primaryContainer else colors.onSurface.copy(alpha = .045f), CircleShape),
            contentAlignment = Alignment.Center) {
            val description = if (observation == null) label else "$label · ${observation.title}, ${observation.localTime}"
            Icon(painterResource(R.drawable.ic_observation_bell), description, Modifier.size(21.dp),
                tint = if (active) colors.onPrimaryContainer else colors.primary)
            if (active) Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(8.dp).background(colors.primary, CircleShape))
        }
    }
}

private fun leadLabel(minutes: Int) = when (minutes) {
    30 -> "30 мин"
    60 -> "1 ч"
    120 -> "2 ч"
    360 -> "6 ч"
    else -> "24 ч"
}

private fun needsPermission(context: Context) = Build.VERSION.SDK_INT >= 33 &&
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

@Composable
private fun NotificationSettings() {
    val context = LocalContext.current
    var error by remember { mutableStateOf(false) }
    Text("Уведомления отключены в Android", color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium)
    AstroTextButton("Настройки уведомлений", {
        val manager = context.getSystemService(NotificationManager::class.java)
        val blockedChannel = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(OBSERVING_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        val intent = if (blockedChannel) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_CHANNEL_ID, OBSERVING_CHANNEL)
        else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        try {
            context.startActivity(intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        } catch (_: ActivityNotFoundException) {
            error = true
        } catch (_: SecurityException) {
            error = true
        }
    }, Modifier.testTag("notification-settings"))
    if (error) Text("Откройте настройки AstroPhoto в Android", style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ReminderEditor(
    event: Observation, existing: SkyReminder?, enabled: Boolean, setEnabled: (Boolean) -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now = plannerNow(60_000L)
    val choices = event.availableLeads(now)
    var minutes by rememberSaveable { mutableIntStateOf(existing?.minutes ?: 60) }
    val chosen = minutes.takeIf { it in choices } ?: choices.lastOrNull()
    val planned = chosen?.let { SkyReminder(event, it) }
    var requestedLead by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val blocked = !enabled && (denied || !needsPermission(context))
    fun submit(value: SkyReminder?) {
        if (busy) return
        busy = true
        scope.launch {
            val result = if (value == null) SkyReminders.cancel(context, event.key)
                else SkyReminders.save(context, value)
            busy = false
            when (result) {
                ReminderResult.OK -> close()
                ReminderResult.EXPIRED -> error = "Это время уже прошло"
                ReminderResult.FAILED -> error = "Не удалось изменить напоминание"
                ReminderResult.BLOCKED -> {
                    denied = true
                    setEnabled(false)
                }
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        setEnabled(granted && SkyReminders.enabled(context))
        denied = !granted
        if (granted && requestedLead > 0) submit(SkyReminder(event, requestedLead))
        requestedLead = 0
    }
    SessionAlbumSheet("Напоминание", close, dismissible = !busy) {
        val colors = MaterialTheme.colorScheme
        Text(event.title, style = MaterialTheme.typography.titleMedium)
        Text("${event.location} · ${event.zone.id} · ${event.at.atZone(event.zone).year}", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
        val time = if (event.shower) "Наблюдать" else "Снимать"
        Text("$time · ${event.localTime}", style = MaterialTheme.typography.titleMedium, color = colors.primary)
        if (existing != null && existing.observation.at != event.at) {
            Text("Сейчас напоминание стоит на ${existing.localTime}", style = MaterialTheme.typography.bodySmall)
        }
        if (planned == null) {
            Text("До наблюдения меньше получаса", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("Предупредить за", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (value in choices) FilterChip(chosen == value, { minutes = value },
                    label = { Text(leadLabel(value)) }, modifier = Modifier.testTag("lead-$value"), enabled = !busy)
            }
            Text("Уведомление · ${planned.localTime}", style = MaterialTheme.typography.bodyLarge)
            Text(if (event.shower) "Android может задержать уведомление."
                else "Прогноз может измениться. Android иногда задерживает уведомления.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (blocked) NotificationSettings()
            else {
                val label = when {
                    !enabled -> "Разрешить и напомнить"
                    existing != null -> "Сохранить"
                    else -> "Напомнить"
                }
                AstroPrimaryButton(label, {
                    error = null
                    if (needsPermission(context)) {
                        requestedLead = planned.minutes
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else submit(planned)
                }, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("save-reminder"), enabled = !busy)
            }
        }
        error?.let { Text(it, color = colors.error) }
        if (existing != null) AstroTextButton("Отменить напоминание", { submit(null) },
            Modifier.fillMaxWidth().testTag("cancel-reminder"), enabled = !busy)
    }
}
