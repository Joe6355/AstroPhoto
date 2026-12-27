package com.joe6355.astrophoto

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroTestTags
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.OrbitArtwork
import com.joe6355.astrophoto.ui.OrbitScene
import com.joe6355.astrophoto.ui.theme.AstroColors

@Composable
fun AstroHomeScreen(
    onOpenCamera: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    recentSession: SessionSummary? = null,
    onOpenRecentSession: () -> Unit = onOpenSessions,
    nativeAdContent: (@Composable () -> Unit)? = null,
    onOpenPlanner: (() -> Unit)? = null
) {
    var sceneIndex by rememberSaveable { mutableIntStateOf(OrbitScene.METEORS.ordinal) }
    val scene = OrbitScene.entries[sceneIndex]
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val heroText = if (light) AstroColors.TextPrimary else MaterialTheme.colorScheme.onBackground
    val heroSecondary = if (light) AstroColors.TextSecondary else MaterialTheme.colorScheme.onSurfaceVariant
    val heroAccent = if (light) AstroColors.Primary else MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier.fillMaxSize().safeDrawingPadding()) {
        val density = LocalDensity.current
        val compactLandscape = maxWidth >= 500.dp && maxHeight < 420.dp && density.fontScale <= 1.3f
        val wide = compactLandscape || (maxWidth >= 700.dp && maxHeight >= 420.dp)
        val heroHeight = if (wide) (maxHeight - 40.dp).coerceIn(286.dp, 540.dp) else 286.dp
        val contentHeight = maxHeight - 32.dp
        val hero: @Composable (Modifier) -> Unit = { slot ->
            Box(slot.heightIn(min = heroHeight).clip(MaterialTheme.shapes.large)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large),
                propagateMinConstraints = true) {
                OrbitArtwork(Modifier.matchParentSize(), scene = scene, animated = true)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.SpaceBetween) {
                    Box(Modifier.heightIn(min = 66.dp)) {
                        FlowRow(Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp, top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("AstroPhoto", Modifier.align(Alignment.CenterVertically),
                                style = MaterialTheme.typography.titleSmall, color = heroText)
                            AstroTextButton(onClick = { sceneIndex = (sceneIndex + 1) % OrbitScene.entries.size },
                                modifier = Modifier.align(Alignment.CenterVertically).testTag("home-scene-switch")) {
                                Text("${scene.label} ›", color = heroAccent, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("ВАША СЛЕДУЮЩАЯ НОЧЬ", style = MaterialTheme.typography.labelMedium,
                            color = heroAccent, letterSpacing = 1.2.sp)
                        Text("Ближе\nк звёздам.", color = heroText,
                            style = MaterialTheme.typography.displaySmall.copy(fontSize = 38.sp, lineHeight = 40.sp,
                                fontWeight = FontWeight.Normal, letterSpacing = (-1).sp))
                        Text("От первого кадра\nдо вашего снимка неба.", style = MaterialTheme.typography.bodyMedium,
                            color = heroSecondary)
                    }
                }
            }
        }
        val actions: @Composable (Modifier) -> Unit = { slot ->
            Column(slot, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column {
                    AstroPrimaryButton("Начать съёмку", onOpenCamera,
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(AstroTestTags.HomePrimaryAction))
                    onOpenPlanner?.let {
                        AstroSecondaryButton("План съёмки", it, Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 52.dp))
                    }
                    FlowRow(Modifier.fillMaxWidth().testTag(AstroTestTags.HomeSecondaryNavigation),
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        AstroTextButton("Настройки", onOpenSettings)
                        AstroTextButton("Камера", onOpenCamera)
                        AstroTextButton("Обработка", onOpenSessions)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (recentSession == null) "Ваши съёмки" else "Продолжить работу",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    AstroTextButton("Все", onOpenSessions)
                }
                Card(
                    onClick = if (recentSession == null) onOpenSessions else onOpenRecentSession,
                    modifier = Modifier.fillMaxWidth().testTag(AstroTestTags.HomeSessions),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                    recentSession?.let { session ->
                        SessionCover(session, Modifier.size(58.dp, 68.dp).clip(MaterialTheme.shapes.small), maxSize = 160)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(recentSession?.sessionName ?: "Кадры и готовые результаты",
                            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(recentSession?.let { "Основные: ${it.lightFrames} · Тёмные: ${it.darkFrames}" }
                            ?: "Откройте съёмки, чтобы выбрать кадры для обработки.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (recentSession == null) "Открыть съёмки →" else "Открыть съёмку →",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    }
                }
            }
        }

        // The home panel is a single scrollable item. Measure the actions first so
        // the hero starts at its final height, even when the ad arrives later.
        Column(Modifier.fillMaxSize().testTag(AstroTestTags.HomeScreen)
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val panel = Modifier.fillMaxWidth().testTag(AstroTestTags.HomeMainContent)
            if (wide) {
                Row(panel, horizontalArrangement = Arrangement.spacedBy(if (compactLandscape) 16.dp else 24.dp),
                    verticalAlignment = if (compactLandscape) Alignment.Top else Alignment.CenterVertically) {
                    hero(Modifier.weight(if (compactLandscape) 1f else 1.15f))
                    Column(Modifier.weight(if (compactLandscape) 1f else 0.85f),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        actions(Modifier.fillMaxWidth())
                        nativeAdContent?.invoke()
                    }
                }
            } else {
                Layout(modifier = panel, content = {
                    hero(Modifier.fillMaxWidth())
                    actions(Modifier.fillMaxWidth())
                }) { children, constraints ->
                    val controls = children[1].measure(constraints)
                    val gap = 16.dp.roundToPx()
                    val available = (contentHeight.roundToPx() - controls.height - gap).coerceAtLeast(0)
                    val sky = children[0].measure(constraints.copy(minHeight = available))
                    layout(constraints.maxWidth, sky.height + gap + controls.height) {
                        sky.placeRelative(0, 0)
                        controls.placeRelative(0, sky.height + gap)
                    }
                }
                nativeAdContent?.invoke()
            }
        }
    }
}
