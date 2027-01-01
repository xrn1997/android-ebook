package com.ebook.common.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ebook.common.R
import com.ebook.common.domain.BookComment
import com.xrn1997.common.ui.RefreshableList

@Composable
fun CommentList(
    state: CommentFeedState,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    row: @Composable (BookComment) -> Unit,
) {
    if (state.loadError != null) {
        EmptyState(
            icon = Icons.Filled.Warning,
            title = stringResource(R.string.comment_load_failed),
            hint = state.loadError,
            actionText = stringResource(R.string.retry),
            onAction = onRefresh,
            modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        )
        return
    }
    val comments = state.list
    val refresh = state.refresh
    RefreshableList(
        isRefreshing = refresh.isRefreshing,
        isLoadingMore = refresh.isLoadingMore,
        onRefresh = onRefresh,
        onLoadMore = onLoadMore,
        enableLoadMore = comments.isNotEmpty() && !refresh.isRefreshing,
        hasMoreData = refresh.hasMoreData,
        loadMoreFailed = refresh.loadMoreFailed,
        modifier = modifier,
    ) { listState ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = CommonUiTokens.pagePadding,
                vertical = CommonUiTokens.listSpacing,
            ),
            verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
        ) {
            items(comments, key = { it.id }) { row(it) }
            if (comments.isNotEmpty()) pageFooter(listState, refresh, onLoadMore, onRetryLoadMore)
        }
    }
}
