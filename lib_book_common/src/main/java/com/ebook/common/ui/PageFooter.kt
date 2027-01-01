package com.ebook.common.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ebook.common.R
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.ui.LoadMoreFooter
import com.xrn1997.common.ui.LoadMoreState
import com.xrn1997.common.ui.loadMoreStateOf

/** 短列表没有触底手势，给它手动翻页入口。失败只能重试，沿用控制器的分页状态。 */
fun LazyListScope.pageFooter(
    listState: LazyListState,
    refresh: RefreshSnapshot,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    if (refresh.isRefreshing) return
    val state = loadMoreStateOf(refresh.isLoadingMore, refresh.loadMoreFailed, refresh.hasMoreData)
    item(key = "ebook_page_footer") {
        if (state == LoadMoreState.Idle) {
            val fits by remember(listState) { derivedStateOf { listState.contentFits() } }
            if (fits) {
                TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.load_more))
                }
            }
        } else {
            LoadMoreFooter(state, onRetry = onRetry)
        }
    }
}

/** 只量首尾数据行。把按钮也算进高度会导致临界尺寸下按钮反复出现和消失。 */
private fun LazyListState.contentFits(): Boolean {
    val layout = layoutInfo
    val first = layout.visibleItemsInfo.firstOrNull() ?: return false
    if (first.index != 0) return false
    val last = layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 2 } ?: return false
    return last.offset + last.size - first.offset <= layout.viewportEndOffset - layout.afterContentPadding
}
