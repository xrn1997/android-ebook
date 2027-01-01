package com.ebook.book.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.book.view.ReadBookControl
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.SectionLabel

/** 切换翻页方式时由宿主在新视口就绪后换算阅读位置。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSettingPanel(
    onDismiss: () -> Unit,
    onTurnModeChanged: (Int) -> Unit,
) {
    val settings by ReadBookControl.settings.collectAsStateWithLifecycle()
    val canKeyTurn = settings.canKeyTurn
    val canClickTurn = settings.canClickTurn
    val turnModeIndex = settings.turnModeIndex
    ModalBottomSheet(onDismissRequest = onDismiss, dragHandle = null) {
        ReaderPanelColumn {
            SheetHeader(stringResource(R.string.setting))
            Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))
            SectionLabel(stringResource(R.string.reader_section_turn))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    PanelChoiceRow(
                        icon = Icons.Outlined.SwapHoriz,
                        label = stringResource(R.string.turn_mode_page),
                        description = stringResource(R.string.turn_mode_page_desc),
                        selected = turnModeIndex == 0,
                        onSelect = {
                            ReadBookControl.updateTurnModeIndex(0)
                            onTurnModeChanged(0)
                        },
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = ReaderChromeTokens.switchDividerIndent),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    PanelChoiceRow(
                        icon = Icons.Outlined.SwapVert,
                        label = stringResource(R.string.turn_mode_scroll),
                        description = stringResource(R.string.turn_mode_scroll_desc),
                        selected = turnModeIndex == 1,
                        onSelect = {
                            ReadBookControl.updateTurnModeIndex(1)
                            onTurnModeChanged(1)
                        },
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    PanelSwitchRow(
                        icon = Icons.AutoMirrored.Outlined.VolumeUp,
                        label = stringResource(R.string.volume_key_turn),
                        description = stringResource(R.string.volume_key_turn_desc),
                        checked = canKeyTurn,
                        onCheckedChange = {
                            ReadBookControl.setCanKeyTurn(it)
                        },
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = ReaderChromeTokens.switchDividerIndent),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    PanelSwitchRow(
                        icon = Icons.Outlined.TouchApp,
                        label = stringResource(R.string.click_turn),
                        description = stringResource(R.string.click_turn_desc),
                        checked = canClickTurn,
                        onCheckedChange = {
                            ReadBookControl.setCanClickTurn(it)
                        },
                        iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
    }
}
