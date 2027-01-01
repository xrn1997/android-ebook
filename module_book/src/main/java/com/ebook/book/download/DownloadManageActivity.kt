package com.ebook.book.download

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.ui.BookCover
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.InfoChip
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_COVER_URL
import com.ebook.common.ui.preview.SAMPLE_SOURCE_URL
import com.ebook.common.ui.preview.sampleDownloadChapter
import com.ebook.common.util.reportFailure
import com.ebook.db.dao.ActiveDownload
import com.permissionx.guolindev.PermissionX
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Book.DOWNLOAD_PATH)
class DownloadManageActivity : BaseMviComposeActivity<
    DownloadManageState,
    DownloadManageIntent,
    DownloadCenterNotice,
    DownloadManageViewModel,
    >() {
    override val viewModel: DownloadManageViewModel by viewModels()

    private var directFromReader = false

    companion object {
        private const val TAG = "DownloadManageActivity"
        const val EXTRA_FOCUS_CHAPTER = "extra_focus_chapter"
        private const val EXTRA_OPEN_PICK = "extra_open_pick"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.download_manage_title)
        val entryId = intent.getStringExtra(RouteArgs.ENTRY_ID)?.takeIf(String::isNotBlank)
        directFromReader = savedInstanceState?.getBoolean(EXTRA_OPEN_PICK) ?: (entryId != null)
        if (directFromReader && entryId != null && viewModel.uiState.value.step == DownloadCenterStep.Books) {
            viewModel.dispatch(
                DownloadManageIntent.OpenBook(
                    entryId = entryId,
                    focusChapter = intent.getIntExtra(EXTRA_FOCUS_CHAPTER, -1),
                )
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_OPEN_PICK, directFromReader)
        super.onSaveInstanceState(outState)
    }

    override suspend fun handleEffect(effect: DownloadCenterNotice) {
        fun failure(cause: Throwable, @StringRes message: Int) {
            reportFailure(TAG, cause, getString(message)) { showToast(it) }
        }
        when (effect) {
            DownloadCenterNotice.StartRestricted -> showToast(getString(R.string.download_start_restricted))
            is DownloadCenterNotice.LoadFailed -> failure(effect.cause, R.string.download_center_load_failed)
            is DownloadCenterNotice.UpdateFailed -> failure(effect.cause, R.string.download_center_update_failed)
            is DownloadCenterNotice.EnqueueFailed -> failure(effect.cause, R.string.download_center_enqueue_failed)
        }
    }

    @Composable
    override fun PageContent(state: DownloadManageState) {
        DownloadCenterContent(
            step = state.step,
            groups = state.groups,
            bookSheet = state.bookSheet,
            isDirectFromReader = directFromReader,
            onBackToBooks = { viewModel.dispatch(DownloadManageIntent.BackToBooks) },
            onFinish = ::finish,
            onOpenBook = { group ->
                viewModel.dispatch(DownloadManageIntent.OpenBook(group.entryId))
            },
            onConfirmDownload = { selected ->
                (state.bookSheet as? BookSelectionState.Ready)?.selection?.let { expected ->
                    requestDownloadPermission {
                        viewModel.dispatch(DownloadManageIntent.ConfirmDownload(expected, selected))
                    }
                }
            },
            onPauseBook = { viewModel.dispatch(DownloadManageIntent.PauseBook(it.book)) },
            onResumeBook = { viewModel.dispatch(DownloadManageIntent.ResumeBook(it.book)) },
            onCancelBook = { selection ->
                directFromReader = false
                viewModel.dispatch(DownloadManageIntent.CancelBook(selection.book))
                viewModel.dispatch(DownloadManageIntent.BackToBooks)
            },
            onRetry = { viewModel.dispatch(DownloadManageIntent.RefreshSelection) },
        )
    }

    /** 拒绝通知权限仍可提交下载。 */
    fun requestDownloadPermission(onResult: () -> Unit) {
        PermissionX
            .init(this)
            .permissions(PermissionX.permission.POST_NOTIFICATIONS)
            .request { _: Boolean, _: List<String?>?, _: List<String?>? -> onResult() }
    }
}

/** 阅读器直达选章时返回阅读器，取消整本下载后则回到任务列表。 */
@Composable
internal fun DownloadCenterContent(
    step: DownloadCenterStep,
    groups: List<DownloadBookGroup>,
    bookSheet: BookSelectionState?,
    /** 阅读器直达态：二级返回时直接退出本页，而不是回落一级 */
    isDirectFromReader: Boolean,
    onBackToBooks: () -> Unit,
    onFinish: () -> Unit,
    onOpenBook: (DownloadBookGroup) -> Unit,
    /** 确认下载（通知权限已在壳层问过，无论授予与否都会走到这里） */
    onConfirmDownload: (Set<Int>) -> Unit,
    onPauseBook: (BookChapterSelection) -> Unit,
    onResumeBook: (BookChapterSelection) -> Unit,
    /** 已确认的「取消本书」：壳层据此清掉直达标记并回一级 */
    onCancelBook: (BookChapterSelection) -> Unit,
    onRetry: () -> Unit,
) {
    BackHandler(enabled = step is DownloadCenterStep.PickBook) {
        if (isDirectFromReader) {
            // 阅读器直达态：返回直接退出本页回阅读器，不再回落一级
            onFinish()
        } else {
            // 从一级点书进入的二级：返回回一级（既有栈语义）
            onBackToBooks()
        }
    }

    when (step) {
        is DownloadCenterStep.Books -> DownloadManageScreen(
            groups = groups,
            onOpenBook = onOpenBook
        )

        is DownloadCenterStep.PickBook -> {
            // 取消本书二次确认：书维度操作归书上下文（二级操作面板触发），确认后回一级
            var pendingCancelBook by remember { mutableStateOf<BookChapterSelection?>(null) }
            BookChapterSelectPage(
                state = bookSheet ?: BookSelectionState.Loading,
                onConfirm = onConfirmDownload,
                // 暂停/继续都只作用于「本书」这一维度，不需要二次确认：
                // 暂停不丢任务、继续只是恢复取篇，两者都可逆（ADR-0036 决策 1/3）
                onPauseBook = onPauseBook,
                onResumeBook = onResumeBook,
                onCancelBook = { selection -> pendingCancelBook = selection },
                onRetry = onRetry,
            )
            pendingCancelBook?.let { ready ->
                AlertDialog(
                    onDismissRequest = { pendingCancelBook = null },
                    title = { Text(stringResource(R.string.download_manage_cancel_book_title)) },
                    text = {
                        Text(stringResource(R.string.download_manage_cancel_book_confirm, ready.bookName))
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingCancelBook = null
                            onCancelBook(ready)
                        }) {
                            Text(
                                stringResource(R.string.download_manage_cancel_book),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingCancelBook = null }) {
                            Text(stringResource(com.ebook.common.R.string.cancel))
                        }
                    }
                )
            }
        }
    }
}

/**
 * 一级：按书下载列表（**无状态根**，只吃分组数据与回调）。
 *
 * - 书行 = [CommonItemCard]（12dp 圆角、listSpacing 行距）：封面 + 书名 + 覆盖率进度条 +
 *   进行态副行（「正在下载 第 M 章」，仅 Progress 期间展示）+ 合并元信息行
 *   （「已缓存 y/z · 剩余 N 章」）；尾箭头；整行点击进入该书选章二级页。
 * - 行内信息层级：进度条紧贴书名（长期覆盖率一眼可见），下载中的活进度用主色副行
 *   插在进度条与元信息之间——「正在发生的事」优先于「累计的事实」。
 * - 本页不放集中控制按钮（播放/暂停/取消）：全局状态由行内进行态表达，操作经通知或
 *   二级页上下文承接（设计修订：去掉 FAB 与「取消全部」，保持「只展示 + 导航」单一职责）。
 */
@Composable
fun DownloadManageScreen(
    groups: List<DownloadBookGroup>,
    onOpenBook: (DownloadBookGroup) -> Unit
) {
    if (groups.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.CloudDownload,
            title = stringResource(R.string.download_manage_no_task),
            hint = stringResource(R.string.download_manage_empty_hint),
            modifier = Modifier.fillMaxSize()
        )
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                // 基类 Scaffold 在带工具栏页面不注入系统栏 insets（内容 edge-to-edge），
                // 末行需自行避开手势条，否则最后一本书被导航条压住
                .navigationBarsPadding()
                .padding(horizontal = CommonUiTokens.pagePadding),
            contentPadding = PaddingValues(
                top = CommonUiTokens.listSpacing,
                bottom = CommonUiTokens.sectionSpacing
            ),
            verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)
        ) {
            items(groups, key = { it.entryId }) { group ->
                DownloadBookRow(
                    group = group,
                    onClick = { onOpenBook(group) }
                )
            }
        }
    }
}

/**
 * 单本书的下载行：封面 + 书名（尾随「已暂停」胶囊）+ 覆盖率进度 + 进行态副行 + 元信息行 + 尾箭头。
 *
 * 取消本书/暂停本书/继续下载都不在行内（在二级页操作面板）；本行只负责「点进去选章」，
 * 暂停态只**展示**不在此处切换——一级维持「只展示 + 导航」的单一职责（见 ADR-0035 修订说明）。
 * 元信息把两个进度口径合并为一行展示：「已缓存 y/z 章」是全书覆盖率的长期事实、
 * 「剩余 N 章」是本批队列的瞬时余量（口径分立见 [DownloadBookGroup]），合并只省一行、
 * 语义仍是两件事；下载中的活进度（主色副行）单独占一行，不与元信息混排。
 */
@Composable
private fun DownloadBookRow(
    group: DownloadBookGroup,
    onClick: () -> Unit,
) {
    val coverageRatio = remember(group.totalChapters, group.cachedChapters) {
        if (group.totalChapters > 0) group.cachedChapters.toFloat() / group.totalChapters else 0f
    }

    CommonItemCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BookCover(
                url = group.coverUrl,
                modifier = Modifier.size(width = 48.dp, height = 64.dp),
                contentDescription = group.bookName
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                // 书名行尾挂「已暂停」胶囊：暂停是书级事实（任务保留、取篇跳过，见 ADR-0036），
                // 不标出来时一级只剩「剩余 N 章」却一直不推进，用户无从判断是卡住还是被自己暂停了
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = group.bookName,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (group.paused) {
                        Spacer(modifier = Modifier.width(6.dp))
                        InfoChip(
                            text = stringResource(R.string.download_manage_paused_tag),
                            shape = CommonUiTokens.pillShape,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            textStyle = MaterialTheme.typography.labelSmall,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { coverageRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                // 进行态优先于静态元信息：下载中的书，活进度（主色）紧跟进度条
                group.activeChapter?.let { active ->
                    Text(
                        text = stringResource(
                            R.string.download_manage_downloading_chapter_format,
                            active.number,
                            active.task.durChapterName
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Text(
                    text = stringResource(
                        R.string.download_manage_meta_format,
                        group.cachedChapters,
                        group.totalChapters,
                        group.remaining
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 预览：一级书行四种长相——常规 / **正在下载** / **已暂停** / 超长书名。
 *
 * 一行一个判据，全部是「写坏了不报错、只是少画或多画一块」的形态：
 * - `activeChapter != null` 才插那行主色「正在下载 第 M 章 · 章名」——它插在进度条与元信息之间，
 *   漏判就会在暂停/完成后仍显示「正在下载」（进度数据确实还在推进时最容易误显）；
 * - `paused` 才挂「已暂停」胶囊，且它挂的是 `tertiaryContainer`（与下载中的主色分开，
 *   两种状态同色就分不出「在跑」与「被我叫停」）；
 * - 超长书名要省略在书名那一列里，不能把尾箭头挤出可视区。
 * 覆盖率进度条按 `cachedChapters / totalChapters` 现算：四行给了四个不同比例（含 0 与满），
 * 全给同一个比例就看不出防除零那条分支。
 */
@PreviewLightDark
@Composable
private fun DownloadManageScreenPreview() {
    AppPreview {
        DownloadManageScreen(groups = previewDownloadGroups(), onOpenBook = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun DownloadManageEmptyPreview() {
    AppPreview {
        DownloadManageScreen(groups = emptyList(), onOpenBook = {})
    }
}

private fun previewDownloadGroups(): List<DownloadBookGroup> {
    val active = sampleDownloadChapter(
        index = 93,
        noteUrl = "$SAMPLE_SOURCE_URL/book/2",
        bookName = "长安小吏",
    )
    return listOf(
        DownloadBookGroup(
            entryId = "preview-1",
            bookName = "山海拾遗",
            coverUrl = SAMPLE_COVER_URL,
            remaining = 36,
            totalChapters = 128,
            cachedChapters = 92,
        ),
        DownloadBookGroup(
            entryId = "preview-2",
            bookName = "长安小吏",
            coverUrl = SAMPLE_COVER_URL,
            remaining = 12,
            totalChapters = 96,
            cachedChapters = 84,
            activeChapter = ActiveDownload(active, 93),
        ),
        DownloadBookGroup(
            entryId = "preview-3",
            bookName = "星轨编年史",
            coverUrl = SAMPLE_COVER_URL,
            remaining = 61,
            totalChapters = 210,
            cachedChapters = 0,
            paused = true,
        ),
        DownloadBookGroup(
            entryId = "preview-4",
            bookName = "一部书名长得该被省略掉后半段的示例作品",
            coverUrl = SAMPLE_COVER_URL,
            remaining = 0,
            totalChapters = 64,
            cachedChapters = 64,
        ),
    )
}
