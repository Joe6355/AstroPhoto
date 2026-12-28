package com.joe6355.astrophoto.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.res.painterResource
import com.joe6355.astrophoto.R
import com.joe6355.astrophoto.ui.theme.LocalTransitionsEnabled
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AstroScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    contentModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            AstroTopBar(title = title, onBack = onBack, actions = actions)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(contentModifier),
                content = content
            )
        }
    }
}

@Composable
fun AstroTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    iconBack: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val titleBelowActions = LocalDensity.current.fontScale >= 1.5f
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AstroSpacing.Md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(
                min = if (titleBelowActions && onBack == null) 0.dp else 56.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AstroSpacing.Sm)
        ) {
            if (onBack != null) {
                if (iconBack) FilledTonalIconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_photo_back), contentDescription = "Назад")
                } else AstroTextButton(text = "Назад", onClick = onBack)
            }
            if (titleBelowActions) {
                Spacer(Modifier.weight(1f))
            } else {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            actions()
        }
        if (titleBelowActions) {
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth().padding(bottom = AstroSpacing.Sm),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun AstroPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    AstroPrimaryButton(onClick, modifier, enabled) { Text(text) }
}

@Composable
internal fun AstroPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = PaddingValues(horizontal = AstroSpacing.Lg, vertical = AstroSpacing.Sm),
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.small,
        colors = colors,
        contentPadding = contentPadding
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center)) { content() }
    }
}

@Composable
fun AstroSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(horizontal = AstroSpacing.Lg, vertical = AstroSpacing.Sm)
    ) {
        Text(text, textAlign = TextAlign.Center)
    }
}

@Composable
fun AstroTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    AstroTextButton(onClick, modifier, enabled) { Text(text) }
}

@Composable
internal fun AstroTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(AstroSpacing.Sm),
    content: @Composable RowScope.() -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        contentPadding = contentPadding,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center)) { content() }
    }
}

@Composable
fun AstroCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier.padding(AstroSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(AstroSpacing.Sm),
            content = content
        )
    }
}

@Composable
fun AstroSection(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AstroSpacing.Md)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        supportingText?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

@Composable
fun <T> AstroSegmentedControl(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val textStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val labels = options.map(label)
    val widestWordPx = remember(labels, textMeasurer, textStyle) {
        labels.maxOfOrNull {
            textMeasurer.measure(it, style = textStyle).multiParagraph.minIntrinsicWidth
        } ?: 0f
    }
    val minimumCellWidth = maxOf(
        48.dp,
        with(LocalDensity.current) { widestWordPx.toDp() } + AstroSpacing.Sm * 2 + 1.dp
    )
    val gap = 2.dp
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
    ) {
        val columnsThatFit = ((maxWidth + gap) / (minimumCellWidth + gap)).toInt()
            .coerceIn(1, options.size.coerceAtLeast(1))
        val rowCount = (options.size + columnsThatFit - 1) / columnsThatFit
        // Balance the rows so four choices become 2 × 2 rather than 3 + 1.
        val columns = if (rowCount == 0) 1 else (options.size + rowCount - 1) / rowCount
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            options.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    row.forEach { option ->
                        val isSelected = option == selected
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 48.dp)
                                .semantics {
                                    this.selected = isSelected
                                    role = Role.RadioButton
                                }
                                .clickable(enabled = enabled) { onSelected(option) },
                            color = when {
                                !isSelected -> MaterialTheme.colorScheme.surfaceVariant
                                enabled -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = when {
                                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(AstroSpacing.Sm)) {
                                Text(label(option), modifier = Modifier.fillMaxWidth(),
                                    style = textStyle, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
fun <T> AstroTabRow(
    tabs: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AstroSpacing.Sm)
    ) {
        tabs.forEach { tab ->
            FilterChip(
                selected = tab == selected,
                onClick = { onSelected(tab) },
                label = { Text(label(tab), maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    }
}

@Composable
fun AstroSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true
) {
    Box(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clip(MaterialTheme.shapes.small)
                .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(vertical = AstroSpacing.Xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AstroSpacing.Md)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                description?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

@Composable
fun AstroInfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val style = MaterialTheme.typography.bodyMedium
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    if (LocalDensity.current.fontScale >= 1.3f) {
        Column(modifier.fillMaxWidth()) {
            Text(label, style = style, color = hint)
            Text(value, style = style, fontWeight = FontWeight.Medium)
        }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AstroSpacing.Md)) {
            Text(label, Modifier.weight(0.42f), style = style, color = hint)
            Text(value, Modifier.weight(0.58f), style = style, textAlign = TextAlign.End, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun AstroEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) = AstroMessageState(title, message, modifier, MaterialTheme.colorScheme.onSurfaceVariant, action)

@Composable
fun AstroErrorState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) = AstroMessageState(title, message, modifier, MaterialTheme.colorScheme.error, action)

@Composable
private fun AstroMessageState(
    title: String,
    message: String,
    modifier: Modifier,
    titleColor: Color,
    action: (@Composable () -> Unit)?
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(AstroSpacing.Xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AstroSpacing.Sm)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

@Composable
fun AstroLoadingState(
    message: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(AstroSpacing.Xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AstroSpacing.Md)
    ) {
        CircularProgressIndicator()
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AstroExpandableSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateSectionSize()
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто" }
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Свернуть" else "Открыть") {
                        expanded = !expanded
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = AstroSpacing.Md, vertical = AstroSpacing.Sm),
                horizontalArrangement = Arrangement.spacedBy(AstroSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                AstroChevron(angle = if (expanded) -90f else 90f)
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(top = AstroSpacing.Sm),
                verticalArrangement = Arrangement.spacedBy(AstroSpacing.Xs),
                content = content
            )
        }
    }
}

@Composable
fun AstroProgressPanel(
    title: String,
    step: String,
    progress: Float?,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val startedAtNanos = System.nanoTime()
        while (true) {
            delay(1_000)
            elapsedSeconds = (System.nanoTime() - startedAtNanos) / 1_000_000_000L
        }
    }
    val stagePercent = progress
        ?.takeIf { it > 0f && it < 1f }
        ?.let { (it * 100).toInt().coerceIn(1, 99) }

    AstroCard(modifier = modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(step, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Работает · ${formatProcessingElapsed(elapsedSeconds)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            stagePercent?.let {
                Text(
                    text = "$it% этапа",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // Общего линейного процента у многоэтапной обработки нет. Непрерывная
        // анимация честно показывает, что задача продолжает выполняться.
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        onCancel?.let { AstroTextButton("Остановить", it, modifier = Modifier.align(Alignment.End)) }
    }
}

internal fun formatProcessingElapsed(totalSeconds: Long): String {
    val safeSeconds = totalSeconds.coerceAtLeast(0L)
    val hours = safeSeconds / 3_600
    val minutes = (safeSeconds % 3_600) / 60
    val seconds = safeSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

@Composable
fun AstroConfirmationDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { AstroPrimaryButton(confirmText, onConfirm) },
        dismissButton = { AstroTextButton("Отмена", onDismiss) },
        containerColor = MaterialTheme.colorScheme.surface
    )
}

@Composable
fun AstroPanelHandle(modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .height(5.dp)
            .width(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.outline)
    )
}

@Composable
internal fun Modifier.animateSectionSize(): Modifier =
    if (LocalTransitionsEnabled.current) animateContentSize(tween(200)) else this

@Composable
internal fun AstroChevron(
    modifier: Modifier = Modifier,
    angle: Float = 0f,
    tint: Color = MaterialTheme.colorScheme.primary
) {
    val rotation = if (angle != 0f && LocalTransitionsEnabled.current) {
        animateFloatAsState(angle, tween(180), label = "chevron").value
    } else angle
    Icon(painterResource(R.drawable.ic_album_arrow), null, modifier.size(20.dp).rotate(rotation), tint)
}

@Composable
internal fun AstroPagerButton(pager: PagerState, forward: Boolean) {
    val scope = rememberCoroutineScope()
    val animated = LocalTransitionsEnabled.current
    val page = pager.currentPage + if (forward) 1 else -1
    IconButton(
        enabled = page in 0 until pager.pageCount && !pager.isScrollInProgress,
        onClick = {
            scope.launch {
                if (page in 0 until pager.pageCount) {
                    if (animated) pager.animateScrollToPage(page) else pager.scrollToPage(page)
                }
            }
        }
    ) {
        Icon(
            painterResource(R.drawable.ic_photo_back),
            if (forward) "Следующий кадр" else "Предыдущий кадр",
            Modifier.rotate(if (forward) 180f else 0f)
        )
    }
}
