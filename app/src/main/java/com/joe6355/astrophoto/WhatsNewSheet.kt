package com.joe6355.astrophoto

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.AstroPrimaryButton

@Composable
internal fun WhatsNewSheet(onDismiss: () -> Unit) {
    SessionAlbumSheet("Что нового в ${BuildConfig.VERSION_NAME}", onDismiss) {
        Highlight(R.drawable.ic_album_scan, "Карта неба и наведение",
            "В «Плане съёмки» выберите цель на карте. Совместите прицел камеры с кругом цели.")
        Highlight(R.drawable.ic_album_layers, "Звёзды на ваших фото",
            "Откройте JPEG и нажмите «Звёзды». Имена звёзд, линии созвездий и метки галактик работают без интернета.")
        Highlight(R.drawable.ic_album_images, "Поиск по объекту",
            "Нажмите «Распознать объекты» в сессии. В «Съёмках» выберите «По объекту», чтобы найти кадры по названию или номеру.")
        AstroPrimaryButton("Понятно", onDismiss, Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@Composable
private fun Highlight(@DrawableRes icon: Int, title: String, description: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = colors.primary,
            modifier = Modifier.size(40.dp).background(colors.primary.copy(alpha = .12f), CircleShape).padding(9.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}
