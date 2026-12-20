package com.ebook.book.sync

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ebook.book.R
import com.ebook.book.manager.BitIntentDataManager
import com.ebook.book.reader.BookReadViewModel
import com.ebook.book.reader.ReadBookActivity
import com.ebook.common.analyze.local.EpubSizeLimitException
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.util.formatSize
import com.ebook.common.util.reportFailure
import com.ebook.common.util.userMessage
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint
import java.text.DateFormat
import java.time.Instant
import java.util.Date

@AndroidEntryPoint
@Route(path = KeyCode.Book.LIBRARY_PROGRESS_PATH)
internal class LibraryProgressActivity :
    BaseMviComposeActivity<ProgressState, ProgressIntent, ProgressEffect, LibraryProgressViewModel>() {
    override val viewModel: LibraryProgressViewModel by viewModels()
    private var refreshOnReturn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.library_progress_title)
    }

    override fun onResume() {
        super.onResume()
        if (refreshOnReturn) {
            refreshOnReturn = false
            viewModel.dispatch(ProgressIntent.Refresh)
        }
    }

    @Composable
    override fun PageContent(state: ProgressState) {
        LibraryProgressScreen(state) { viewModel.dispatch(it) }
    }

    override suspend fun handleEffect(effect: ProgressEffect) {
        when (effect) {
            ProgressEffect.Close -> finish()
            is ProgressEffect.Read -> if (viewModel.active()) {
                val key = BitIntentDataManager.putData(effect.resume)
                try {
                    startActivity(Intent(this, ReadBookActivity::class.java).apply {
                        putExtra("from", BookReadViewModel.OPEN_FROM_APP)
                        putExtra("data_key", key)
                    })
                    refreshOnReturn = true
                } catch (error: Exception) {
                    BitIntentDataManager.cleanData(key)
                    reportFailure("LibraryProgress", error, getString(R.string.reader_load_failed)) { showToast(it) }
                }
            }
            is ProgressEffect.Failure -> {
                val message = when (effect.cause) {
                    is EpubSizeLimitException -> getString(R.string.library_epub_too_large)
                    else -> effect.cause.userMessage().ifBlank { getString(R.string.library_progress_error) }
                }
                reportFailure("LibraryProgress", effect.cause, message) { showToast(it) }
            }
        }
    }
}

@Composable
internal fun LibraryProgressScreen(state: ProgressState, send: (ProgressIntent) -> Unit) {
    val review = state.review
    var confirmation by remember(review) { mutableStateOf<ProgressAction?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(CommonUiTokens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
    ) {
        if (review != null) Text(review.book.title, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.library_progress_scope), style = MaterialTheme.typography.bodyMedium)
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.notice?.let {
            val message = when (it) {
                ProgressNotice.FAILED -> R.string.library_progress_error
                ProgressNotice.UNAVAILABLE -> R.string.library_progress_unavailable
                ProgressNotice.CHANGED -> R.string.library_progress_changed
                ProgressNotice.UNMATCHED -> R.string.library_progress_unmatched
                ProgressNotice.VERIFIED -> R.string.library_progress_verified
                ProgressNotice.UPLOADED -> R.string.library_progress_uploaded
            }
            Text(stringResource(message), color = MaterialTheme.colorScheme.primary)
        }
        if (review != null) {
            ProgressCards(review)
            if (review.canVerify) {
                OutlinedButton(onClick = { confirmation = ProgressAction.VERIFY }, enabled = !state.busy) {
                    Text(stringResource(R.string.library_progress_verify))
                }
            }
            if (review.local != null && review.local == review.saved) {
                Text(stringResource(R.string.library_progress_equal), color = MaterialTheme.colorScheme.primary)
            }
            if (review.target != null) {
                Button(
                    onClick = { confirmation = ProgressAction.READ },
                    modifier = Modifier.fillMaxWidth(), enabled = !state.busy,
                ) { Text(stringResource(R.string.library_progress_read)) }
            }
            if (review.canUpload) {
                OutlinedButton(
                    onClick = { confirmation = ProgressAction.UPLOAD },
                    modifier = Modifier.fillMaxWidth(), enabled = !state.busy,
                ) { Text(stringResource(R.string.library_progress_upload)) }
            }
        }
        TextButton(onClick = { send(ProgressIntent.Refresh) }, enabled = !state.busy) {
            Text(stringResource(R.string.refresh))
        }
    }
    if (review != null && !state.busy) confirmation?.let { action ->
        ProgressConfirmation(review, action, dismiss = { confirmation = null }) {
            confirmation = null
            send(ProgressIntent.Confirm(action, review))
        }
    }
}

private fun dateText(date: Date): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date)

@Composable
private fun ProgressCards(review: ProgressReview) {
    CommonItemCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)) {
            Text(stringResource(R.string.library_progress_here), style = MaterialTheme.typography.titleMedium)
            when {
                review.localUrl == null -> Text(stringResource(
                    if (review.canVerify) R.string.library_progress_no_file else R.string.library_progress_no_link
                ))
                review.local == null -> Text(stringResource(R.string.library_progress_bad_local))
                else -> {
                    PositionLabel(review.local)
                    review.localDate?.takeIf { it > 0 }?.let {
                        Text(stringResource(R.string.library_progress_local_time, dateText(Date(it))),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    CommonItemCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)) {
            Text(stringResource(R.string.library_progress_there), style = MaterialTheme.typography.titleMedium)
            val remote = review.remote
            when {
                remote == null -> Text(stringResource(R.string.library_progress_no_server))
                review.saved == null -> Text(stringResource(R.string.library_progress_bad_remote))
                else -> {
                    PositionLabel(review.saved)
                    Text(stringResource(R.string.library_progress_revision, remote.revision),
                        style = MaterialTheme.typography.bodySmall)
                    val time = remember(remote.updatedAt) {
                        runCatching { dateText(Date.from(Instant.parse(remote.updatedAt))) }.getOrNull()
                    }
                    time?.let {
                        Text(stringResource(R.string.library_progress_remote_time, it),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (review.localUrl != null && review.target == null) {
                        Text(stringResource(R.string.library_progress_no_chapter), color = MaterialTheme.colorScheme.error)
                    }
                    if (review.target?.titleOnly == true) {
                        Text(stringResource(R.string.library_progress_by_title, review.target.chapter + 1))
                    }
                }
            }
        }
    }
}

@Composable
private fun PositionLabel(position: ChapterPosition) {
    Text(stringResource(R.string.library_progress_chapter, position.index + 1, position.name))
    Text(
        stringResource(if (position.anchor == null) R.string.library_progress_chapter_only else R.string.library_progress_anchor),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ProgressConfirmation(
    review: ProgressReview, action: ProgressAction, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val label = when (action) {
        ProgressAction.VERIFY -> R.string.library_progress_verify
        ProgressAction.UPLOAD -> R.string.library_progress_upload
        ProgressAction.READ -> R.string.library_progress_read
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)) {
                when (action) {
                    ProgressAction.VERIFY -> Text(stringResource(
                        R.string.library_progress_verify_body, formatSize(review.book.size)
                    ))
                    ProgressAction.UPLOAD -> {
                        val local = checkNotNull(review.local)
                        val accuracy = if (local.anchor == null) R.string.library_progress_begin else R.string.library_progress_precise
                        Text(stringResource(R.string.library_progress_upload_body, local.name, stringResource(accuracy)))
                        review.remote?.let {
                            Text(stringResource(R.string.library_progress_replace, it.revision))
                        }
                    }
                    ProgressAction.READ -> {
                        val target = checkNotNull(review.target)
                        Text(stringResource(R.string.library_progress_read_body, target.chapter + 1, checkNotNull(review.saved).name))
                        if (target.anchor == null) Text(stringResource(R.string.library_progress_chapter_only))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.library_progress_confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
