package com.ebook.book.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.ebook.book.R
import com.ebook.common.ui.preview.AppPreview

@PreviewLightDark
@Composable
private fun LightPanelContentPreview() {
    AppPreview {
        Column {
            for (level in listOf(null, 0, 128, 255)) {
                LightPanelContent(
                    brightness = level ?: 204,
                    followSystem = level == null,
                    onBrightnessChange = {},
                    onSystemBrightnessRestore = {},
                    onFollowSystemChange = {},
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun PanelChoiceRowPreview() {
    AppPreview {
        Column {
            PanelChoiceRow(
                icon = Icons.Outlined.SwapHoriz,
                label = stringResource(R.string.turn_mode_page),
                description = stringResource(R.string.turn_mode_page_desc),
                selected = true,
                onSelect = {},
                iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            PanelChoiceRow(
                icon = Icons.Outlined.SwapVert,
                label = stringResource(R.string.turn_mode_scroll),
                description = stringResource(R.string.turn_mode_scroll_desc),
                selected = false,
                onSelect = {},
                iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            PanelChoiceRow(
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
                label = "一条足够长的标签用来看它会不会把右侧的单选钮挤走",
                description = "说明文字同样给到换行的长度：两行文案与 36dp 图标块、尾部单选钮同行时，" +
                    "行高与垂直居中只能在这张图上量得准",
                selected = false,
                onSelect = {},
            )
        }
    }
}
