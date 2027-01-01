package com.ebook.book.sync

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryComment
import com.ebook.book.MAX_COMMENT_LENGTH
import com.ebook.book.R
import com.ebook.book.validComment
import com.ebook.common.R as CommonR
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState

/** 以服务器书籍 ID 为唯一讨论范围，页面不接收公开章节评论键。 */
@Composable
internal fun LibraryDiscussion(
    state: LibrarySyncState,
    book: LibraryBook,
    send: (LibraryIntent) -> Unit,
) {
    val owner = state.ownedBook
    if (owner != null && state.access != null) {
        AccessPanel(state, book, owner, state.access, send)
        return
    }
    var deleteBook by remember(owner) { mutableStateOf(false) }
    var deleting by remember(book.id, state.sessionId) { mutableStateOf<LibraryComment?>(null) }
    val ready = !state.failed && !state.busy
    Column(Modifier.fillMaxSize().padding(horizontal = CommonUiTokens.pagePadding)) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = CommonUiTokens.listSpacing),
            verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
        ) {
            item {
                Text(book.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.library_visibility),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow {
                    TextButton(onClick = { send(LibraryIntent.Refresh) }, enabled = !state.busy) {
                        Text(stringResource(R.string.refresh))
                    }
                    if (owner != null) {
                        TextButton(onClick = { send(LibraryIntent.ManageAccess(owner)) }, enabled = ready) {
                            Text(stringResource(R.string.library_share))
                        }
                        TextButton(onClick = { deleteBook = true }, enabled = ready) {
                            Text(stringResource(R.string.library_delete_book), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (!state.busy && state.comments.isEmpty()) {
                item {
                    EmptyState(
                        Icons.Outlined.Forum,
                        stringResource(if (state.failed) R.string.library_failure else R.string.library_no_comments),
                        Modifier.fillMaxWidth(),
                    )
                }
            }
            items(state.comments, key = { it.id }) { comment ->
                CommonItemCard(Modifier.fillMaxWidth()) {
                    Column {
                        Text(
                            stringResource(R.string.library_comment_author, comment.username, comment.userId.toString()),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(comment.content, style = MaterialTheme.typography.bodyLarge)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(comment.createdAt, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                            if (state.canDeleteComment(comment)) {
                                TextButton(onClick = { deleting = comment }, enabled = ready) {
                                    Text(stringResource(CommonR.string.delete))
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = CommonUiTokens.listSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.draft,
                onValueChange = { send(LibraryIntent.Edit(it)) },
                enabled = ready,
                modifier = Modifier.weight(1f),
                maxLines = 3,
                isError = state.draft.isNotBlank() && !state.draft.trim().validComment(),
                placeholder = { Text(stringResource(R.string.library_draft, MAX_COMMENT_LENGTH)) },
            )
            Button(onClick = { send(LibraryIntent.Post) }, enabled = ready && state.draft.trim().validComment()) {
                Text(stringResource(R.string.send))
            }
        }
    }

    if (owner != null && deleteBook) {
        AlertDialog(
            onDismissRequest = { deleteBook = false },
            title = { Text(stringResource(R.string.library_delete_book)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.library_delete_impact, book.title))
                }
            },
            confirmButton = {
                TextButton(
                    enabled = ready,
                    onClick = {
                        deleteBook = false
                        send(LibraryIntent.DeleteBook(owner))
                    },
                ) {
                    Text(stringResource(R.string.library_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteBook = false }) { Text(stringResource(CommonR.string.cancel)) }
            },
        )
    }
    deleting?.takeIf(state::canDeleteComment)?.let { selected ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_comment_title)) },
            text = {
                Text(
                    if (selected.userId == state.userId) stringResource(R.string.tv_pop_delete_comment)
                    else stringResource(R.string.library_moderate, selected.username, selected.userId.toString()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    send(LibraryIntent.Delete(selected))
                }) { Text(stringResource(CommonR.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(CommonR.string.cancel)) }
            },
        )
    }
}

@Composable
private fun AccessPanel(
    state: LibrarySyncState,
    book: LibraryBook,
    owner: OwnedBook,
    access: BookAccess,
    send: (LibraryIntent) -> Unit,
) {
    var adding by remember(owner) { mutableStateOf(false) }
    var input by remember(owner) { mutableStateOf("") }
    var decision by remember(owner) { mutableStateOf<LibraryIntent.Share?>(null) }
    val dismiss = {
        if (adding) {
            adding = false
            input = ""
        } else {
            send(LibraryIntent.CloseAccess)
        }
    }
    BackHandler(enabled = !state.busy, onBack = dismiss)
    Column(Modifier.fillMaxSize().padding(horizontal = CommonUiTokens.pagePadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                book.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = dismiss, enabled = !state.busy) {
                Text(stringResource(if (adding) CommonR.string.cancel else R.string.library_close))
            }
        }
        when {
            state.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            access.failed -> {
                Text(stringResource(R.string.library_access_failure))
                TextButton(onClick = { send(LibraryIntent.ManageAccess(owner)) }) {
                    Text(stringResource(CommonR.string.retry))
                }
            }
            adding -> Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
            ) {
                val grant = LibraryIntent.Share(owner, input.toLongOrNull() ?: 0L, enabled = true)
                val valid = state.allows(grant)
                Text(stringResource(R.string.library_ask_uid))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = input,
                    onValueChange = { value ->
                        if (value.length <= 19 && value.all { it in '0'..'9' }) input = value
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(stringResource(R.string.library_receiver)) },
                    isError = input.isNotEmpty() && !valid,
                )
                if (input.isNotEmpty() && !valid) {
                    Text(
                        stringResource(R.string.library_invalid_reader),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(onClick = { decision = grant }, enabled = valid) {
                    Text(stringResource(R.string.library_grant))
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = CommonUiTokens.listSpacing),
                verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
            ) {
                item { ShareNotice(book) }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.library_readers, access.readers.size),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Button(onClick = { adding = true }) { Text(stringResource(R.string.library_add_reader)) }
                    }
                }
                items(access.readers, key = { it.userId }) { reader ->
                    val revoke = LibraryIntent.Share(owner, reader.userId, enabled = false)
                    CommonItemCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(reader.username, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    stringResource(R.string.library_reader_id, reader.userId.toString()),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            TextButton(onClick = { decision = revoke }, enabled = state.allows(revoke)) {
                                Text(stringResource(R.string.library_revoke))
                            }
                        }
                    }
                }
            }
        }
    }
    decision?.let { change ->
        AlertDialog(
            onDismissRequest = { decision = null },
            title = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val action = stringResource(if (change.enabled) R.string.library_grant else R.string.library_revoke)
                    Text(stringResource(R.string.library_confirm_access, change.userId.toString(), action))
                    ShareNotice(book)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        decision = null
                        adding = false
                        input = ""
                        send(change)
                    },
                    enabled = !state.busy && state.allows(change),
                ) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { decision = null }) { Text(stringResource(CommonR.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ShareNotice(book: LibraryBook) {
    Text(stringResource(
        if (book.format == "network") R.string.library_share_link else R.string.library_share_file
    ))
}
