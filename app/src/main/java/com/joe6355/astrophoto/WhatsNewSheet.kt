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
        Highlight(R.drawable.ic_album_route, "Карта засветки",
            "Удерживайте точку на карте, чтобы открыть маршрут в навигаторе.")
        Highlight(R.drawable.ic_album_trails, "Звёздные треки",
            "Снимите серию со штатива и соедините следы звёзд в дуги.")
        Highlight(R.drawable.ic_album_images, "Моя коллекция",
            "В «Съёмках» теперь видно, какие звёзды и созвездия вы уже сняли.")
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
