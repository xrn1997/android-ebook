package com.ebook.book.reader

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrightnessHigh
import androidx.compose.material.icons.outlined.BrightnessLow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonUiTokens
import kotlin.math.roundToInt

/** 跟随系统时保留最后一次手动亮度，用户关闭跟随后立即恢复。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LightPanel(activity: Activity, onDismiss: () -> Unit) {
    var state by remember { mutableStateOf(ReaderBrightness.load(activity)) }

    ModalBottomSheet(
        onDismissRequest = {
            ReaderBrightness.save(activity, state)
            onDismiss()
        },
        dragHandle = null
    ) {
        LightPanelContent(
            brightness = state.light,
            followSystem = state.followSystem,
            onBrightnessChange = { value ->
                state = state.copy(light = value)
                ReaderBrightness.applyToWindow(activity, value)
            },
            onSystemBrightnessRestore = { ReaderBrightness.followSystem(activity) },
            onFollowSystemChange = { follow -> state = state.copy(followSystem = follow) },
        )
    }
}

@Composable
fun LightPanelContent(
    brightness: Int,
    followSystem: Boolean,
    onBrightnessChange: (Int) -> Unit,
    onSystemBrightnessRestore: () -> Unit,
    onFollowSystemChange: (Boolean) -> Unit,
) {
    fun setFollowSys(follow: Boolean) {
        onFollowSystemChange(follow)
        if (follow) {
            onSystemBrightnessRestore()
        } else {
            onBrightnessChange(brightness)
        }
    }

    ReaderPanelColumn {
        SheetHeader(stringResource(R.string.luminance))
        Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))
        CommonCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.reader_current_brightness),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = if (followSystem) {
                            stringResource(R.string.brightness_auto)
                        } else {
                            val percent = (ReaderBrightness.fraction(brightness) * 100).roundToInt()
                            stringResource(R.string.reader_brightness_percent_format, percent)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (followSystem) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.BrightnessLow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ReaderSlider(
                        value = brightness.toFloat(),
                        valueRange = 0f..255f,
                        enabled = !followSystem,
                        onValueChange = { value ->
                            onBrightnessChange(value.roundToInt())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                        contentDescription = stringResource(R.string.luminance)
                    )
                    Icon(
                        imageVector = Icons.Outlined.BrightnessHigh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                PanelSwitchRow(
                    icon = Icons.Outlined.Tune,
                    label = stringResource(R.string.follow_system_brightness),
                    description = stringResource(R.string.follow_system_brightness_desc),
                    checked = followSystem,
                    onCheckedChange = { setFollowSys(it) }
                )
            }
        }
    }
}
