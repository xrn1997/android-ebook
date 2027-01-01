package com.ebook.book.download

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.book.reader.ReaderFastScroll
import com.ebook.common.ui.BookCover
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.InfoChip
import kotlinx.coroutines.launch

private val FabSize = 56.dp
private val FabEdgePadding = 16.dp
private val PanelFabGap = 12.dp
private val PanelBottomOffset = FabEdgePadding + FabSize + PanelFabGap
private val BottomOverlayReserve = PanelBottomOffset + FabEdgePadding
private val FabZoneHeight = FabEdgePadding + FabSize + 8.dp
private const val PanelWidthFraction = 0.86f
private const val SelectionTintAlpha = 0.08f
private val SelectionRailWidth = 3.dp
private val HeaderActionWidth = 76.dp
private val HeaderActionHeight = 48.dp
private val HeaderActionGap = 4.dp

@Composable
fun BookChapterSelectPage(
    state: BookSelectionState,
    onConfirm: (Set<Int>) -> Unit,
    onPauseBook: (BookChapterSelection) -> Unit,
    onResumeBook: (BookChapterSelection) -> Unit,
    onCancelBook: (BookChapterSelection) -> Unit,
    onRetry: () -> Unit,
) {
    when (state) {
        is BookSelectionState.Loading -> LoadingState()
        is BookSelectionState.Absent -> EmptyState(
            icon = Icons.Outlined.SearchOff,
            title = stringResource(R.string.download_center_not_on_shelf),
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
        )
        is BookSelectionState.Failed -> EmptyState(
            icon = Icons.Outlined.ErrorOutline,
            title = stringResource(R.string.load_failed),
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            actionText = stringResource(CommonR.string.retry),
            onAction = onRetry,
        )
        is BookSelectionState.Ready -> BookChapterSelectContent(
            selection = state.selection,
            onConfirm = onConfirm,
            onPauseBook = { onPauseBook(state.selection) },
            onResumeBook = { onResumeBook(state.selection) },
            onCancelBook = { onCancelBook(state.selection) },
        )
    }
}

@Composable
private fun LoadingState() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            strokeWidth = 3.dp,
            modifier = Modifier.size(32.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.download_center_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun BookChapterSelectContent(
    selection: BookChapterSelection,
    onConfirm: (Set<Int>) -> Unit,
    onPauseBook: () -> Unit,
    onResumeBook: () -> Unit,
    onCancelBook: () -> Unit,
) {
    val chapters = selection.chapters
    var selected by remember(selection.book, chapters) {
        mutableStateOf(selection.initialSelected)
    }
    var capConfirmVisible by remember(selected) { mutableStateOf(false) }
    var rangeDialogVisible by remember { mutableStateOf(false) }
    val plan = remember(selection, selected) { ChapterDownloadPlan(selection, selected) }

    fun submitSelection() {
        onConfirm(selected)
        // 本批完成的章不能在暂停后变成下一批强刷任务。
        selected = emptySet()
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(selection.book) {
        val focus = selection.focusChapter
        if (focus in chapters.indices) listState.scrollToItem(focus)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BookSelectionHeader(
            selection = selection,
            selectedCount = selected.size,
            plan = plan,
            onAction = {
                when (plan.bookAction) {
                    BookDownloadAction.Download ->
                        if (plan.needsConfirmation) capConfirmVisible = true
                        else submitSelection()
                    BookDownloadAction.Pause -> onPauseBook()
                    BookDownloadAction.Resume -> onResumeBook()
                }
            },
            onCancelBook = onCancelBook,
        )
        ChapterSelectionList(
            selection = selection,
            selected = selected,
            listState = listState,
            onChange = { selected = it },
            onSelectUncached = { selected = plan.uncachedIndices },
            onOpenRange = { rangeDialogVisible = true },
            modifier = Modifier.weight(1f),
        )
    }

    if (capConfirmVisible) {
        AlertDialog(
            onDismissRequest = { capConfirmVisible = false },
            title = { Text(stringResource(R.string.download_bulk_confirm_title)) },
            text = {
                Text(stringResource(R.string.download_bulk_confirm_message, plan.effectiveCount))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        capConfirmVisible = false
                        submitSelection()
                    }
                ) {
                    Text(stringResource(R.string.download_bulk_confirm_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { capConfirmVisible = false }) {
                    Text(stringResource(com.ebook.common.R.string.cancel))
                }
            }
        )
    }

    if (rangeDialogVisible) {
        ChapterRangeDialog(
            total = chapters.size,
            initialRange = defaultRangeSelection(chapters.size, selected, selection.focusChapter),
            onDismiss = { rangeDialogVisible = false },
            onConfirm = { range ->
                rangeDialogVisible = false
                selected = range.toSet()
                scope.launch { listState.animateScrollToItem(range.first) }
            },
        )
    }
}

@Composable
private fun BookSelectionHeader(
    selection: BookChapterSelection,
    selectedCount: Int,
    plan: ChapterDownloadPlan,
    onAction: () -> Unit,
    onCancelBook: () -> Unit,
) {
    val actionHint = when {
        plan.effectiveCount > 0 && plan.skippedCount > 0 ->
            stringResource(R.string.download_skip_queued_format, plan.skippedCount)
        plan.effectiveCount == 0 && selectedCount > 0 ->
            stringResource(R.string.download_all_queued_hint)
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CommonUiTokens.pagePadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BookCover(
            url = selection.coverUrl,
            modifier = Modifier.size(width = 48.dp, height = 64.dp),
            contentDescription = selection.bookName
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = selection.bookName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            SelectionChips(selection, selectedCount)
            actionHint?.let {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        BookHeaderActions(
            action = plan.bookAction,
            enabled = plan.actionEnabled,
            cancelEnabled = plan.hasQueue,
            onAction = onAction,
            onCancelBook = onCancelBook,
        )
    }
}

@Composable
private fun SelectionChips(selection: BookChapterSelection, selectedCount: Int) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        InfoChip(
            text = stringResource(R.string.chapter_count_format, selection.chapters.size),
            shape = CommonUiTokens.pillShape,
        )
        if (selectedCount > 0) {
            InfoChip(
                text = stringResource(R.string.download_selected_format, selectedCount),
                shape = CommonUiTokens.pillShape,
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
            )
        }
        val status = when {
            selection.paused -> R.string.download_manage_paused_tag
            selection.activeChapterIndex != null -> R.string.download_manage_active_tag
            selection.queuedIndices.isNotEmpty() -> R.string.download_manage_queued_tag
            else -> null
        }
        if (status != null) {
            InfoChip(
                text = stringResource(status),
                shape = CommonUiTokens.pillShape,
                containerColor = if (selection.paused) colors.tertiaryContainer else colors.primaryContainer,
                contentColor = if (selection.paused) colors.onTertiaryContainer else colors.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun ChapterSelectionList(
    selection: BookChapterSelection,
    selected: Set<Int>,
    listState: LazyListState,
    onChange: (Set<Int>) -> Unit,
    onSelectUncached: () -> Unit,
    onOpenRange: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chapters = selection.chapters
    val density = LocalDensity.current
    var panelExpanded by remember { mutableStateOf(false) }
    // 末章按面板的实测高度留白，大字体下也能滚到面板上方。
    var panelHeight by remember { mutableStateOf(0.dp) }

    Box(modifier.fillMaxWidth().navigationBarsPadding()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),

            contentPadding = PaddingValues(
                start = 12.dp,
                top = 4.dp,
                end = 12.dp,
                bottom = BottomOverlayReserve + panelHeight
            )
        ) {
            items(
                count = chapters.size,
                key = { it },
                contentType = { "chapter" }
            ) { index ->
                DownloadChapterRow(
                    index = index,
                    name = chapters[index].durChapterName,
                    isChecked = index in selected,
                    status = selection.statusAt(index),
                ) {
                    onChange(if (index in selected) selected - index else selected + index)
                }
            }
        }

        ReaderFastScroll(
            listState = listState,
            itemCount = chapters.size,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .padding(bottom = FabZoneHeight + if (panelExpanded) panelHeight else 0.dp)
        )

        AnimatedVisibility(
            enter = fadeIn(),
            exit = fadeOut(),
            visible = panelExpanded,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = FabEdgePadding, bottom = PanelBottomOffset)
                .fillMaxWidth(PanelWidthFraction)
        ) {
            DownloadActionPanel(
                modifier = Modifier.onSizeChanged {
                    panelHeight = with(density) { it.height.toDp() }
                },
                onSelectAll = { onChange(chapters.indices.toSet()) },
                onSelectUncached = onSelectUncached,
                onOpenRange = onOpenRange,
                onClearSelection = { onChange(emptySet()) },
            )
        }
        FloatingActionButton(
            onClick = { panelExpanded = !panelExpanded },
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(FabEdgePadding)
                .size(FabSize)
        ) {
            Icon(
                imageVector = if (panelExpanded) Icons.Outlined.Close else Icons.Outlined.Tune,
                contentDescription = stringResource(
                    if (panelExpanded) R.string.download_manage_panel_collapse
                    else R.string.download_manage_panel_expand
                ),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun DownloadActionPanel(
    modifier: Modifier = Modifier,
    onSelectAll: () -> Unit,
    onSelectUncached: () -> Unit,
    onOpenRange: () -> Unit,
    onClearSelection: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(CommonUiTokens.cardCorner),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 16.dp
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PanelSectionLabel(stringResource(R.string.download_manage_group_select))
            // 勾选组四枚等距铺满：数量固定，位置不随状态变，用户能靠位置记动作
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                PanelToolButton(
                    icon = Icons.Outlined.SelectAll,
                    label = stringResource(R.string.select_all),
                    onClick = onSelectAll,
                )
                PanelToolButton(
                    icon = Icons.Outlined.CloudOff,
                    label = stringResource(R.string.select_uncached),
                    onClick = onSelectUncached,
                )
                PanelToolButton(
                    icon = Icons.Outlined.Numbers,
                    label = stringResource(R.string.download_manage_range),
                    onClick = onOpenRange,
                )
                PanelToolButton(
                    icon = Icons.Outlined.Deselect,
                    label = stringResource(R.string.clear_selection),
                    onClick = onClearSelection,
                )
            }
        }
    }
}

@Composable
private fun PanelSectionLabel(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun PanelToolButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier.size(44.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
    }
}

// 取消与主操作保持固定位置，避免队列变化时误触。
@Composable
private fun BookHeaderActions(
    action: BookDownloadAction,
    enabled: Boolean,
    cancelEnabled: Boolean,
    onAction: () -> Unit,
    onCancelBook: () -> Unit,
) {
    Column(
        modifier = Modifier.width(HeaderActionWidth),
        verticalArrangement = Arrangement.spacedBy(HeaderActionGap)
    ) {
        HeaderActionButton(
            text = stringResource(R.string.download_manage_cancel_book),
            enabled = cancelEnabled,
            filled = false,
            onClick = onCancelBook,
        )
        HeaderActionButton(
            text = stringResource(
                when (action) {
                    BookDownloadAction.Download -> R.string.download_manage_download
                    BookDownloadAction.Pause -> R.string.download_manage_pause_book
                    BookDownloadAction.Resume -> R.string.download_manage_resume_book
                }
            ),
            enabled = enabled,
            filled = true,
            onClick = onAction,
        )
    }
}

@Composable
private fun HeaderActionButton(
    text: String,
    enabled: Boolean,
    filled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(CommonUiTokens.cardCornerSmall)
    val container = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        filled -> MaterialTheme.colorScheme.primary
        else -> Color.Transparent
    }
    val content = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        filled -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.error
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = HeaderActionHeight)
            .clip(shape)
            .background(container)
            .then(
                if (filled) Modifier
                else Modifier.border(
                    BorderStroke(
                        1.dp,
                        if (enabled) MaterialTheme.colorScheme.outlineVariant
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                    ),
                    shape
                )
            )
            .then(
                if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            fontWeight = if (filled && enabled) FontWeight.Medium else null,
            maxLines = 1,
            softWrap = false
        )
    }
}

// 对话框使用从 1 开始的章号，返回从 0 开始的列表位置。
@Composable
private fun ChapterRangeDialog(
    total: Int,
    initialRange: IntRange?,
    onDismiss: () -> Unit,
    onConfirm: (IntRange) -> Unit,
) {
    // 每次展开都是新的一次输入：对话框离开组合树后 remember 随之丢弃，下次进来重取默认值
    var from by remember { mutableStateOf(initialRange?.first?.plus(1)?.toString().orEmpty()) }
    var to by remember { mutableStateOf(initialRange?.last?.plus(1)?.toString().orEmpty()) }
    val range = parseChapterRange(from, to, total)
    val hasInput = from.isNotBlank() || to.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.download_manage_range_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = from,
                        onValueChange = { from = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.download_manage_range_from)) },
                        placeholder = { Text("1") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = to,
                        onValueChange = { to = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.download_manage_range_to)) },
                        placeholder = { Text(total.toString()) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                if (hasInput && range == null) {
                    Text(
                        text = stringResource(R.string.download_manage_range_invalid, total),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { range?.let(onConfirm) },
                enabled = range != null
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.ebook.common.R.string.cancel))
            }
        }
    )
}

@Composable
private fun DownloadChapterRow(
    index: Int,
    name: String,
    isChecked: Boolean,
    status: ChapterDownloadStatus,
    onToggle: () -> Unit,
) {
    val railColor = MaterialTheme.colorScheme.primary
    val tintColor = MaterialTheme.colorScheme.primary.copy(alpha = SelectionTintAlpha)
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(
            if (isChecked) {
                Modifier
                    // 先画指示条，避免圆角裁断相邻勾选行。
                    .drawBehind {
                        drawRect(
                            color = railColor,
                            size = Size(SelectionRailWidth.toPx(), size.height),
                        )
                    }
                    .clip(
                        RoundedCornerShape(
                            topEnd = CommonUiTokens.cardCornerSmall,
                            bottomEnd = CommonUiTokens.cardCornerSmall,
                        )
                    )
                    .background(tintColor)
            } else {
                Modifier
            }
        )
        .toggleable(value = isChecked, role = Role.Checkbox) { onToggle() }
        .padding(horizontal = 8.dp, vertical = 2.dp)
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = isChecked, onCheckedChange = null)
        Text(
            text = stringResource(R.string.chapter_number, index + 1),
            modifier = Modifier.width(34.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (isChecked) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(8.dp))
        val chipText = when (status) {
            ChapterDownloadStatus.DOWNLOADING -> R.string.download_manage_active_tag
            ChapterDownloadStatus.QUEUED -> R.string.download_manage_queued_tag
            ChapterDownloadStatus.CACHED -> R.string.cached_badge
            ChapterDownloadStatus.NOT_DOWNLOADED -> null
        }
        if (chipText != null) {
            InfoChip(
                text = stringResource(chipText),
                shape = CommonUiTokens.pillShape,
                containerColor = if (status == ChapterDownloadStatus.DOWNLOADING) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (status == ChapterDownloadStatus.DOWNLOADING) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textStyle = MaterialTheme.typography.labelSmall,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp)
            )
        }
    }
}
