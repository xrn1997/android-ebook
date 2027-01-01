package com.ebook.book.reader

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ebook.common.ui.CommonUiTokens
import kotlin.math.roundToInt

@Composable
internal fun ReaderPanelColumn(content: @Composable () -> Unit) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = CommonUiTokens.pagePadding)
            .padding(top = ReaderChromeTokens.sheetTopPadding, bottom = ReaderChromeTokens.sheetBottomPadding)
    ) {
        content()
    }
}

@Composable
internal fun SheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

@Composable
internal fun PanelSwitchRow(
    icon: ImageVector,
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) = PanelOption(
    icon, label, description, iconContainerColor, iconContentColor,
    Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
) {
    Switch(checked = checked, onCheckedChange = null)
}

@Composable
internal fun PanelChoiceRow(
    icon: ImageVector,
    label: String,
    description: String,
    selected: Boolean,
    onSelect: () -> Unit,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) = PanelOption(
    icon, label, description, iconContainerColor, iconContentColor,
    Modifier.selectable(selected = selected, enabled = !selected, role = Role.RadioButton, onClick = onSelect),
) {
    RadioButton(selected = selected, onClick = null)
}

@Composable
private fun PanelOption(
    icon: ImageVector,
    label: String,
    description: String,
    iconContainerColor: Color,
    iconContentColor: Color,
    modifier: Modifier,
    control: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .then(modifier)
            .padding(horizontal = ReaderChromeTokens.switchRowPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(ReaderChromeTokens.iconBox),
            shape = RoundedCornerShape(10.dp),
            color = iconContainerColor
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = iconContentColor
                )
            }
        }
        Spacer(modifier = Modifier.width(ReaderChromeTokens.iconGap))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        control()
    }
}

/** 触点按静止时的旋钮直径换算，按下放大时同一位置仍对应同一个值。 */
@Composable
internal fun ReaderSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val density = LocalDensity.current
    var trackWidthPx by remember { mutableIntStateOf(0) }
    var pressed by remember { mutableStateOf(false) }

    val update by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
    val mapThumbPx = with(density) { ReaderChromeTokens.sliderThumbRest.toPx() }
    val travelPx = (trackWidthPx - mapThumbPx).coerceAtLeast(0f)

    fun valueAt(xPx: Float): Float {
        return valueRange.start +
            ((xPx - mapThumbPx / 2f) / travelPx).coerceIn(0f, 1f) * span
    }

    val thumbColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val inactiveTrackColor = if (enabled) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    }
    val thumbSize by animateDpAsState(
        targetValue = if (pressed) {
            ReaderChromeTokens.sliderThumbPressed
        } else {
            ReaderChromeTokens.sliderThumbRest
        },
        label = "readerSliderThumb"
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        label = "readerSliderHalo"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ReaderChromeTokens.sliderHeight)
            .onSizeChanged { trackWidthPx = it.width }
            .then(
                if (enabled && travelPx > 0f && span > 0f) {
                    Modifier.pointerInput(valueRange, travelPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            pressed = true
                            try {
                                update(valueAt(down.position.x))
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    if (!change.pressed) break
                                    update(valueAt(change.position.x))
                                }
                            } finally {
                                pressed = false
                            }
                            finish?.invoke()
                        }
                    }
                } else {
                    Modifier
                }
            )
            .semantics(mergeDescendants = true) {
                contentDescription?.let { this.contentDescription = it }
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps = 0)
                if (!enabled || span <= 0f) {
                    disabled()
                } else {
                    setProgress { requested ->
                        val target = requested.coerceIn(valueRange)
                        if (!target.isFinite() || target == value) return@setProgress false
                        update(target)
                        finish?.invoke()
                        true
                    }
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // 轨道：未填充段通铺，已填充段按 fraction 覆盖（fraction=0 时宽度 0，不露色块）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ReaderChromeTokens.sliderTrackHeight)
                .clip(CircleShape)
                .background(inactiveTrackColor)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .height(ReaderChromeTokens.sliderTrackHeight)
                .clip(CircleShape)
                .background(thumbColor)
        )
        // 按下光晕先画，旋钮叠在其上，两者中心由同一 fraction 保证重合
        val haloPx = with(density) { ReaderChromeTokens.sliderThumbHalo.toPx() }
        Box(
            modifier = Modifier
                .size(ReaderChromeTokens.sliderThumbHalo)
                .offset {
                    IntOffset(
                        (travelPx * fraction + mapThumbPx / 2f - haloPx / 2f).roundToInt(),
                        0
                    )
                }
                .alpha(haloAlpha)
                .clip(CircleShape)
                .background(thumbColor.copy(alpha = 0.14f))
        )
        Box(
            modifier = Modifier
                .size(thumbSize)
                .offset {
                    // 以"静止态旋钮中心"为锚点定位：按下放大时旋钮围绕自身中心生长，
                    // 不会因尺寸变化让触点与旋钮错位（映射基准见函数头注释）
                    val thumbPx = with(density) { thumbSize.toPx() }
                    IntOffset(
                        (mapThumbPx / 2f - thumbPx / 2f + travelPx * fraction).roundToInt(),
                        0
                    )
                }
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}
