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
import com.ebook.common.event.FROM_SEARCH
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.util.reportFailure
import com.ebook.find.mvvm.viewmodel.ChoiceBookEffect
import com.ebook.find.mvvm.viewmodel.ChoiceBookIntent
import com.ebook.find.mvvm.viewmodel.ChoiceBookState
import com.ebook.find.mvvm.viewmodel.ChoiceBookViewModel
import com.ebook.find.view.SearchBookItem
import com.ebook.find.view.findNoticeText
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.ui.RefreshableList
import com.xrn1997.common.ui.loadMoreFooterItem
import dagger.hilt.android.AndroidEntryPoint

/**
 * 分类书籍列表页（Compose 基类，经 [KeyCode.Find.CHOICE_PATH] 路由进入）。
 *
 * - 外壳：lib_common MVI Compose 基类统一提供 Toolbar/副作用/加载与空态覆盖层
 * - 参数：路由 withString 的 url/title 最终落到 intent.extras。url 由
 *   [ChoiceBookViewModel] 经 SavedStateHandle 读取（见 VM KDoc），title 在
 *   [onCreate] 直接读 extras 设工具栏标题（纯 View 状态，留在 View 层）
 *   （不用 TheRouter @Autowired 注入：其生成代码对 String 产生"No cast needed"新警告）
 */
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

    override suspend fun handleEffect(effect: ChoiceBookEffect) {
        when (effect) {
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
                        // 本页整段会话锁定导航参数带进来的那一个源（见 ChoiceBookViewModel.sourceUrl），
                        // 每条 origin 都是同一个名字，摆在条目里只是重复噪声
                        showOrigin = false,
                        onItemClick = {
                            TheRouter.build(KeyCode.Book.DETAIL_PATH)
                                .withInt("from", FROM_SEARCH)
                                .withObject("data", searchBook)
                                .navigation(this@ChoiceBookActivity)
                        },
                        onAddShelf = { viewModel.dispatch(ChoiceBookIntent.AddBookToShelf(searchBook)) }
                    )
                }
                // 触底加载反馈：加载中 / 失败重试 / 没有更多
                loadMoreFooterItem(
                    isLoadingMore = state.refresh.isLoadingMore,
                    loadMoreFailed = state.refresh.loadMoreFailed,
                    hasMoreData = state.refresh.hasMoreData,
                    onRetry = { viewModel.dispatch(ChoiceBookIntent.RetryLoadMore) },
                )
            }
        }
    }

    private companion object {
        private const val TAG = "ChoiceBookActivity"
    }
}
