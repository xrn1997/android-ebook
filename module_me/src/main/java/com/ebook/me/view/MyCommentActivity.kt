package com.ebook.me.view

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.ebook.common.R as CommonR
import com.ebook.common.domain.BookComment
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.ui.CommentFeedState
import com.ebook.common.ui.CommentList
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.InfoChip
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.sampleComments
import com.ebook.common.util.reportFailure
import com.ebook.me.R
import com.ebook.me.mvvm.viewmodel.CommentViewModel
import com.ebook.me.mvvm.viewmodel.MyCommentEffect
import com.ebook.me.mvvm.viewmodel.MyCommentIntent
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Me.COMMENT_PATH, params = ["needLogin", "true"])
class MyCommentActivity :
    BaseMviComposeActivity<CommentFeedState, MyCommentIntent, MyCommentEffect, CommentViewModel>() {
    override val viewModel: CommentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.my_comment_title)
    }

    @Composable
    override fun PageContent(state: CommentFeedState) {
        MyCommentScreen(
            state = state,
            onRefresh = { viewModel.dispatch(MyCommentIntent.Refresh) },
            onLoadMore = { viewModel.dispatch(MyCommentIntent.LoadMore) },
            onRetryLoadMore = { viewModel.dispatch(MyCommentIntent.RetryLoadMore) },
            onCommentClick = { comment ->
                RouteArgs.chapterComments(comment.commentKey, comment.chapterName, comment.bookName)
                    .navigation(this@MyCommentActivity)
            },
            onDelete = { comment -> viewModel.dispatch(MyCommentIntent.DeleteComment(comment.id)) }
        )
    }

    override suspend fun handleEffect(effect: MyCommentEffect) {
        when (effect) {
            MyCommentEffect.Close -> finish()
            MyCommentEffect.Deleted -> showToast(getString(R.string.my_comment_delete_success))
            is MyCommentEffect.Failed -> reportFailure("MyComment", effect.cause) { showToast(it) }
        }
    }
}

@Composable
fun MyCommentScreen(
    state: CommentFeedState,
    onCommentClick: (BookComment) -> Unit,
    onDelete: (BookComment) -> Unit,
    onRefresh: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onRetryLoadMore: () -> Unit = {},
) {
    var showDeleteDialog by remember { mutableStateOf<BookComment?>(null) }

    val modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
    if (state.list.isEmpty() && state.loadError == null) {
        if (!state.refresh.isRefreshing) {
            EmptyState(
                icon = Icons.AutoMirrored.Outlined.Comment,
                title = stringResource(R.string.my_comment_empty_title),
                hint = stringResource(R.string.my_comment_empty_hint),
                modifier = modifier,
            )
        }
    } else {
        CommentList(state, onRefresh, onLoadMore, onRetryLoadMore, modifier) { comment ->
            CommentItem(
                comment = comment,
                onClick = { onCommentClick(comment) },
                onLongClick = { showDeleteDialog = comment },
            )
        }
    }

    showDeleteDialog?.let { comment ->
        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            title = { Text(stringResource(R.string.my_comment_delete_title)) },
            text = { Text(stringResource(R.string.my_comment_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(comment)
                    showDeleteDialog = null
                }) {
                    Text(stringResource(CommonR.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = null }) {
                    Text(stringResource(CommonR.string.cancel))
                }
            }
        )
    }
}

/**
 * 评论条目：书名 + 时间一行、章节 chip、内容摘要（最多 3 行）。
 */
@Composable
fun CommentItem(
    comment: BookComment,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    CommonItemCard(onClick = onClick, onLongClick = onLongClick, shadowElevation = 0.dp) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = comment.bookName ?: "",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = comment.displayTime,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            comment.chapterName?.takeIf { it.isNotEmpty() }?.let { chapterName ->
                Spacer(modifier = Modifier.height(8.dp))
                InfoChip(text = chapterName)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = comment.content ?: "",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun MyCommentScreenPreview() {
    AppPreview {
        MyCommentScreen(
            state = CommentFeedState(list = previewComments()),
            onCommentClick = {},
            onDelete = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun MyCommentScreenEmptyPreview() {
    AppPreview {
        MyCommentScreen(
            state = CommentFeedState(),
            onCommentClick = {},
            onDelete = {},
        )
    }
}

private fun previewComments(): List<BookComment> =
    sampleComments(3).mapIndexed { index, comment ->
        when (index) {
            1 -> comment.copy(chapterName = null)
            2 -> comment.copy(bookName = "一部书名长得会被省略掉后半段的示例作品")
            else -> comment
        }
    }
