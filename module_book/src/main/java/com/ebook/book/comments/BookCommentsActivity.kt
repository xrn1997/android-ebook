package com.ebook.book.comments

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.ebook.book.MAX_COMMENT_LENGTH
import com.ebook.book.R
import com.ebook.common.domain.BookComment
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.ui.Avatar
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommentFeedState
import com.ebook.common.ui.CommentList
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_CURRENT_USER_ID
import com.ebook.common.ui.preview.sampleComments
import com.ebook.common.util.reportFailure
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Book.COMMENT_PATH, params = ["needLogin", "true"])
class BookCommentsActivity : BaseMviComposeActivity<
    BookCommentsState,
    BookCommentsIntent,
    BookCommentsEffect,
    BookCommentsViewModel,
    >() {
    override val viewModel: BookCommentsViewModel by viewModels()

    private var keyboardController: SoftwareKeyboardController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val keys = intent.getStringExtra(RouteArgs.COMMENT_KEY)
            ?.split(",")?.filter(String::isNotBlank).orEmpty()
        val comment = BookComment(
            id = 0, userId = 0, username = "", avatar = "",
            commentKey = intent.getStringExtra(RouteArgs.PRIMARY_COMMENT_KEY) ?: keys.singleOrNull(),
            chapterName = intent.getStringExtra(RouteArgs.CHAPTER_NAME),
            bookName = intent.getStringExtra(RouteArgs.BOOK_NAME),
            content = null, addTime = "",
        )
        viewModel.dispatch(BookCommentsIntent.Init(comment, keys))
    }

    override suspend fun handleEffect(effect: BookCommentsEffect) {
        when (effect) {
            is BookCommentsEffect.ReportError -> reportFailure(TAG, effect.error) { showToast(it) }
            BookCommentsEffect.Close -> finish()
            BookCommentsEffect.InvalidComment -> showToast(getString(R.string.comment_invalid, MAX_COMMENT_LENGTH))
            BookCommentsEffect.CommentDeleted -> showToast(getString(R.string.comment_delete_success))
            BookCommentsEffect.AddCommentSucceeded -> {
                if (viewModel.uiState.value.draft.isNullOrEmpty()) keyboardController?.hide()
            }
        }
    }

    @Composable
    override fun PageContent(state: BookCommentsState) {
        keyboardController = LocalSoftwareKeyboardController.current
        BookCommentsContent(state, viewModel::dispatch)
    }
}

@Composable
internal fun BookCommentsContent(state: BookCommentsState, dispatch: (BookCommentsIntent) -> Unit) {
    val currentUserId = state.feed.currentUserId
    var pendingDelete by remember(currentUserId) { mutableStateOf<BookComment?>(null) }
    Column(modifier = Modifier.fillMaxSize()) {
        CommentList(
            state = state.feed,
            onRefresh = { dispatch(BookCommentsIntent.Refresh) },
            onLoadMore = { dispatch(BookCommentsIntent.LoadMore) },
            onRetryLoadMore = { dispatch(BookCommentsIntent.RetryLoadMore) },
            modifier = Modifier.weight(1f),
        ) { comment ->
            CommentItem(comment) {
                if (isOwnComment(comment.userId, currentUserId)) pendingDelete = comment
            }
        }
        Text(
            text = stringResource(
                if (state.draft == null) R.string.chapter_comments_read_only else R.string.chapter_comments_visibility
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = CommonUiTokens.pagePadding),
        )
        state.draft?.let { draft ->
            CommentInputBar(
                text = draft,
                onTextChange = { dispatch(BookCommentsIntent.EditDraft(it)) },
                onSend = { dispatch(BookCommentsIntent.Send) },
            )
        }
    }
    pendingDelete?.let { comment ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.delete_comment_title)) },
            text = { Text(stringResource(R.string.tv_pop_delete_comment)) },
            confirmButton = {
                TextButton(onClick = {
                    dispatch(BookCommentsIntent.DeleteComment(comment.id))
                    pendingDelete = null
                }) {
                    Text(
                        stringResource(com.ebook.common.R.string.delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(com.ebook.common.R.string.cancel))
                }
            }
        )
    }
}

/** 键盘边衬已由 Scaffold 处理。 */
@Composable
private fun CommentInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = CommonUiTokens.pagePadding,
                end = CommonUiTokens.pagePadding,
                bottom = CommonUiTokens.listSpacing
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier
                .weight(2f)
                .padding(end = CommonUiTokens.listSpacing),
            placeholder = { Text(stringResource(R.string.say_something)) },
            minLines = 1,
            maxLines = 3,
            textStyle = MaterialTheme.typography.bodyMedium
        )
        Button(
            onClick = onSend,
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
        ) {
            Text(stringResource(R.string.send))
        }
    }
}

@Composable
fun CommentItem(comment: BookComment, onLongClick: () -> Unit) {
    CommonItemCard(onLongClick = onLongClick, shadowElevation = 0.dp) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    url = comment.avatar,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = comment.username,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = comment.content ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 40.dp)
            )
            Text(
                text = comment.displayTime,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 5.dp)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BookCommentsEmptyPreview() = CommentsPreview(emptyList())

@Preview(showBackground = true)
@Composable
private fun BookCommentsListPreview() = CommentsPreview(sampleComments(3))

@Preview(showBackground = true, widthDp = 360, heightDp = 440)
@Composable
private fun BookCommentsLoadMoreFailedPreview() =
    CommentsPreview(sampleComments(1), RefreshSnapshot(loadMoreFailed = true))

@Preview(showBackground = true, widthDp = 360, heightDp = 440)
@Composable
private fun BookCommentsNoMorePreview() =
    CommentsPreview(sampleComments(1), RefreshSnapshot(hasMoreData = false))

@Composable
private fun CommentsPreview(comments: List<BookComment>, refresh: RefreshSnapshot = RefreshSnapshot()) {
    AppPreview {
        val feed = CommentFeedState(list = comments, currentUserId = SAMPLE_CURRENT_USER_ID, refresh = refresh)
        BookCommentsContent(BookCommentsState(feed, draft = "")) {}
    }
}

@PreviewLightDark
@Composable
private fun CommentInputBarPreview() {
    AppPreview {
        Column {
            CommentInputBar(text = "", onTextChange = {}, onSend = {})
            CommentInputBar(text = "这一章的伏笔埋在最后一句。", onTextChange = {}, onSend = {})
        }
    }
}
