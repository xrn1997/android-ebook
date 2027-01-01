package com.ebook.find

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ebook.common.event.KeyCode
import com.ebook.common.event.openBookDetail
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.pageFooter
import com.ebook.common.util.reportFailure
import com.ebook.find.mvvm.viewmodel.ChoiceBookEffect
import com.ebook.find.mvvm.viewmodel.ChoiceBookIntent
import com.ebook.find.mvvm.viewmodel.ChoiceBookState
import com.ebook.find.mvvm.viewmodel.ChoiceBookViewModel
import com.ebook.find.view.SearchBookItem
import com.ebook.find.view.findNoticeText
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.ui.RefreshableList
import dagger.hilt.android.AndroidEntryPoint

/** 分类页沿用进入时的书源，标题从路由参数读取。 */
@AndroidEntryPoint
@Route(path = KeyCode.Find.CHOICE_PATH)
class ChoiceBookActivity : BaseMviComposeActivity<
    ChoiceBookState,
    ChoiceBookIntent,
    ChoiceBookEffect,
    ChoiceBookViewModel,
    >() {
    override val viewModel: ChoiceBookViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        toolbarTitle.value = intent.extras?.getString("title").orEmpty()
        super.onCreate(savedInstanceState)
    }

    override fun onOverlayRetry() {
        viewModel.dispatch(ChoiceBookIntent.Refresh)
    }

    override suspend fun handleEffect(effect: ChoiceBookEffect) {
        when (effect) {
            is ChoiceBookEffect.ReportError -> reportFailure(TAG, effect.error) { showToast(it) }
            is ChoiceBookEffect.ShowNotice -> {
                val text = findNoticeText(this, effect.notice)
                reportFailure(TAG, effect.notice.cause, text) { showToast(it) }
            }
        }
    }

    @Composable
    override fun PageContent(state: ChoiceBookState) {
        RefreshableList(
            isRefreshing = state.refresh.isRefreshing,
            isLoadingMore = state.refresh.isLoadingMore,
            onRefresh = { viewModel.dispatch(ChoiceBookIntent.Refresh) },
            onLoadMore = { viewModel.dispatch(ChoiceBookIntent.LoadMore) },
            enableRefresh = true,
            enableLoadMore = true,
            loadMoreFailed = state.refresh.loadMoreFailed,
            hasMoreData = state.refresh.hasMoreData,
        ) { listState ->
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = CommonUiTokens.pagePadding,
                    top = CommonUiTokens.sectionSpacing,
                    end = CommonUiTokens.pagePadding,
                    bottom = CommonUiTokens.pagePadding
                ),
                // 条目为独立圆角卡片（见 SearchBookItem），用间距分隔替代条目内分割线
                verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)
            ) {
                items(state.list, key = { it.noteUrl }) { searchBook ->
                    SearchBookItem(
                        searchBook = searchBook,
                        onShelf = searchBook.noteUrl in state.shelfUrls,
                        showOrigin = false,
                        onItemClick = { searchBook.openBookDetail(this@ChoiceBookActivity) },
                        onAddShelf = { viewModel.dispatch(ChoiceBookIntent.AddBookToShelf(searchBook)) }
                    )
                }
                if (state.list.isNotEmpty()) pageFooter(
                    listState = listState,
                    refresh = state.refresh,
                    onLoadMore = { viewModel.dispatch(ChoiceBookIntent.LoadMore) },
                    onRetry = { viewModel.dispatch(ChoiceBookIntent.RetryLoadMore) },
                )
            }
        }
    }

    private companion object {
        private const val TAG = "ChoiceBookActivity"
    }
}
