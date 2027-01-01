package com.ebook.book.detail

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.book.reader.openReader
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.event.searchBook
import com.ebook.common.ui.BookCover
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.InfoChip
import com.ebook.common.ui.SectionLabel
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_COVER_URL
import com.ebook.common.ui.preview.SAMPLE_SOURCE_URL
import com.ebook.common.util.reportFailure
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Book.DETAIL_PATH)
class BookDetailActivity : BaseMviComposeActivity<
    BookDetailUiState,
    BookDetailIntent,
    BookDetailEffect,
    BookDetailViewModel,
    >() {
    override val viewModel: BookDetailViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val init = intent.searchBook()?.let(BookDetailIntent::InitFromSearch)
            ?: intent.getStringExtra(RouteArgs.ENTRY_ID)?.takeIf(String::isNotBlank)
                ?.let(BookDetailIntent::InitFromBookShelf)
        if (init == null) finish() else viewModel.dispatch(init)
    }

    override suspend fun handleEffect(effect: BookDetailEffect) {
        when (effect) {
            BookDetailEffect.Finish -> finish()
            is BookDetailEffect.ShowNotice -> when (val notice = effect.notice) {
                is BookDetailNotice.ChaptersAppended -> showToast(getString(R.string.chapters_appended, notice.count))
                is BookDetailNotice.AddShelfFailed -> failure(notice.cause, R.string.import_add_failed)
                is BookDetailNotice.RemoveShelfFailed -> failure(notice.cause, R.string.remove_shelf_failed)
                is BookDetailNotice.SourceInvalid -> failure(notice.cause, R.string.book_source_invalid)
            }
        }
    }

    private fun failure(cause: Throwable, message: Int) {
        reportFailure(TAG, cause, getString(message)) { showToast(it) }
    }

    @Composable
    override fun PageContent(state: BookDetailUiState) {
        val name = state.bookShelf?.bookInfo?.name ?: state.searchBook?.name.orEmpty()
        LaunchedEffect(name) { toolbarTitle.value = name }
        BookDetailScreen(
            state = state,
            onReadClick = {
                val current = viewModel.uiState.value
                val shelf = current.bookShelf?.takeIf { current.canRead } ?: return@BookDetailScreen
                try {
                    openReader(shelf)
                    finish()
                } catch (error: Exception) {
                    failure(error, R.string.reader_load_failed)
                }
            },
            onShelfClick = {
                viewModel.dispatch(
                    if (state.inBookShelf) BookDetailIntent.RemoveFromBookShelf else BookDetailIntent.AddToBookShelf
                )
            },
            onRetry = { viewModel.dispatch(BookDetailIntent.RetryLoad) },
            onEditMetaClick = { entry ->
                TheRouter.build(KeyCode.Book.EDIT_BOOK_META_PATH)
                    .withString(RouteArgs.ENTRY_ID, entry.entryId)
                    .navigation(this)
            },
        )
    }

    private companion object {
        const val TAG = "BookDetailActivity"
    }
}

@Composable
internal fun BookDetailScreen(
    state: BookDetailUiState,
    onReadClick: () -> Unit,
    onShelfClick: () -> Unit,
    onRetry: () -> Unit,
    onEditMetaClick: (BookShelfEntity) -> Unit,
) {
    val shelf = state.bookShelf
    val search = state.searchBook
    if (shelf == null && search == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.loading) CircularProgressIndicator() else LoadFailure(onRetry)
        }
        return
    }

    val info = shelf?.bookInfo
    val name = info?.name ?: search?.name.orEmpty()
    val coverUrl = info?.coverUrl ?: search?.coverUrl.orEmpty()
    val author = info?.author ?: search?.author.orEmpty()
    val origin = info?.origin ?: search?.origin.orEmpty()
    val intro = info?.introduce ?: search?.desc.orEmpty()
    val inBookShelf = state.inBookShelf
    val chapterInfo = when {
        shelf == null -> search?.lastChapter?.takeIf { it.isNotEmpty() }
            ?.let { stringResource(R.string.latest_chapter_format, it) }
        inBookShelf -> shelf.chapterList.getOrNull(shelf.durChapter)?.durChapterName
            ?.let { stringResource(R.string.read_progress_format, it) }
            ?: stringResource(R.string.no_chapter)
        else -> shelf.chapterList.lastOrNull()?.durChapterName
            ?.let { stringResource(R.string.latest_chapter_format, it) }
            ?: stringResource(R.string.no_chapter)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = CommonUiTokens.pagePadding)
    ) {
        Spacer(modifier = Modifier.height(CommonUiTokens.pagePadding))

        // 头部：封面 + 信息列（书名/作者/来源标签）
        Row(modifier = Modifier.fillMaxWidth()) {
            BookCover(
                url = coverUrl,
                contentDescription = name,
                modifier = Modifier.size(width = 100.dp, height = 100.dp * 4 / 3)
            )
            Spacer(modifier = Modifier.width(CommonUiTokens.pagePadding))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (author.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = author,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (origin.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    InfoChip(text = stringResource(R.string.source_label, origin))
                }
                if (chapterInfo != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = chapterInfo,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))

        // 简介（分组标题 + 共享卡片容器）
        if (intro.isNotEmpty()) {
            SectionLabel(text = stringResource(R.string.book_intro))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = intro,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        when {
            state.loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            state.loadError -> LoadFailure(onRetry)
        }

        if (state.tocDiverged) {
            Text(
                text = stringResource(R.string.toc_diverged_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        // 操作按钮：书架切换（次要）+ 开始阅读（主要）
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onShelfClick,
                enabled = state.canChangeShelf,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    stringResource(
                        if (inBookShelf) R.string.remove_from_bookshelf else R.string.add_to_shelf
                    )
                )
            }
            Spacer(modifier = Modifier.width(CommonUiTokens.pagePadding))
            Button(
                onClick = onReadClick,
                enabled = state.canRead,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    stringResource(
                        if (inBookShelf) R.string.continue_read else R.string.read
                    )
                )
            }
        }

        state.editableBook?.let { entry ->
            TextButton(
                onClick = { onEditMetaClick(entry) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.edit_book_meta_title))
            }
        }

        Spacer(modifier = Modifier.height(CommonUiTokens.pagePadding))
    }
}

@Composable
private fun LoadFailure(onRetry: () -> Unit) {
    EmptyState(
        icon = Icons.Outlined.CloudOff,
        title = stringResource(R.string.load_failed),
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        hint = stringResource(R.string.load_failed_hint),
        actionText = stringResource(CommonR.string.retry),
        onAction = onRetry,
    )
}

@Preview(showBackground = true)
@Composable
private fun BookDetailScreenPreview(
    @PreviewParameter(DetailPreview::class) state: BookDetailUiState,
) {
    AppPreview {
        BookDetailScreen(state, onReadClick = {}, onShelfClick = {}, onRetry = {}, onEditMetaClick = {})
    }
}

private class DetailPreview : PreviewParameterProvider<BookDetailUiState> {
    private val info = BookInfoEntity(
        name = "山海拾遗", author = "临渊客", origin = "样例原生源", coverUrl = SAMPLE_COVER_URL,
        introduce = "山与海之间遗落的旧事，一册写完便再寻不到第二份。",
    )
    private val shelf = BookShelfEntity(
        noteUrl = "$SAMPLE_SOURCE_URL/book/1", entryId = "sample", bookInfo = info,
        chapterList = listOf(ChapterListEntity(durChapterName = "第 128 章 北望")),
    )
    private val ready = BookDetailUiState(bookShelf = shelf, loading = false)
    private val samples = listOf(
        "等待中" to BookDetailUiState(),
        "已在书架" to ready,
        "未加书架" to ready.copy(bookShelf = shelf.copy(entryId = "")),
        "无目录" to ready.copy(bookShelf = shelf.copy(chapterList = emptyList())),
        "拉取中" to ready.copy(loading = true),
        "加载失败" to BookDetailUiState(loading = false, loadError = true),
        "目录分叉" to ready.copy(tocDiverged = true),
    )

    override val values = samples.asSequence().map { it.second }
    override fun getDisplayName(index: Int) = samples[index].first
}
