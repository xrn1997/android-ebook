package com.ebook.book.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryIntegrityException
import com.ebook.api.library.fileMime
import com.ebook.book.R
import com.ebook.book.importer.DuplicateDispositionDialog
import com.ebook.book.importer.DuplicateResolution
import com.ebook.book.importer.ImportNotice
import com.ebook.common.R as CommonR
import com.ebook.common.analyze.local.EpubSizeLimitException
import com.ebook.common.event.FROM_SEARCH
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.SectionLabel
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.util.formatSize
import com.ebook.common.util.reportFailure
import com.ebook.common.util.userMessage
import com.therouter.TheRouter
import com.therouter.router.Route
import com.therouter.router.matchRouteMap
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

private class CreateBookDocument : ActivityResultContract<LibraryBook, Uri?>() {
    override fun createIntent(context: Context, input: LibraryBook): Intent =
        ActivityResultContracts.CreateDocument(fileMime(input.format))
            .createIntent(context, documentName(input.title, input.format))

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        ActivityResultContracts.CreateDocument("*/*").parseResult(resultCode, intent)
}

@AndroidEntryPoint
@Route(path = KeyCode.Book.LIBRARY_SYNC_PATH)
class LibrarySyncActivity :
    BaseMviComposeActivity<LibrarySyncState, LibraryIntent, LibraryEffect, LibrarySyncViewModel>() {
    override val viewModel: LibrarySyncViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.library_sync)
    }

    @Composable
    override fun PageContent(state: LibrarySyncState) {
        // 换号时注销旧结果回调，清空输入、确认框和滚动位置。
        key(state.sessionId) { SessionContent(state) }
    }

    @Composable
    private fun SessionContent(state: LibrarySyncState) {
        // 旋转沿用 ViewModel 的会话。进程重建或重新登录后旧选择失效，即使 UID 相同。
        var pickerSession by rememberSaveable { mutableStateOf<String?>(null) }
        var savingBook by rememberSaveable { mutableStateOf<Long?>(null) }
        val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val session = pickerSession
            pickerSession = null
            if (uri != null && session != null) viewModel.dispatch(LibraryIntent.Upload(session, uri))
        }
        val save = rememberLauncherForActivityResult(CreateBookDocument()) { uri ->
            val session = pickerSession
            val book = viewModel.uiState.value.books.find { it.id == savingBook }
            pickerSession = null
            savingBook = null
            if (uri != null && book != null && session != null) {
                viewModel.dispatch(LibraryIntent.Save(session, book, uri))
            }
        }
        fun pickDocument(book: LibraryBook? = null) {
            if (state.sessionId != viewModel.uiState.value.sessionId || pickerSession != null) return
            pickerSession = state.sessionId
            savingBook = book?.id
            try {
                if (book == null) {
                    upload.launch(arrayOf(fileMime("txt"), fileMime("epub"), fileMime("pdf"), "application/octet-stream"))
                } else {
                    save.launch(book)
                }
            } catch (failure: RuntimeException) {
                pickerSession = null
                savingBook = null
                reportFailure(TAG, failure, getString(R.string.library_picker_failed)) { showToast(it) }
            }
        }
        BackHandler(enabled = state.discussion != null && !state.busy) {
            viewModel.dispatch(LibraryIntent.CloseDiscussion)
        }
        LibrarySyncScreen(
            state = state,
            send = { if (state.sessionId == viewModel.uiState.value.sessionId) viewModel.dispatch(it) },
            onLogin = { TheRouter.build(KeyCode.Login.LOGIN_PATH).navigation(this) },
            onSources = if (remember { matchRouteMap(KeyCode.Find.SOURCE_SYNC_PATH) != null }) {
                { TheRouter.build(KeyCode.Find.SOURCE_SYNC_PATH).navigation(this) }
            } else null,
            onUpload = { pickDocument() },
            onSave = { pickDocument(it) },
            onProgress = { book ->
                if (state.sessionId == viewModel.uiState.value.sessionId) {
                    TheRouter.build(KeyCode.Book.LIBRARY_PROGRESS_PATH)
                        .withLong("book_id", book.id)
                        .withLong("reader_id", state.userId)
                        .navigation(this)
                }
            },
        )
    }

    override suspend fun handleEffect(effect: LibraryEffect) {
        when (effect) {
            LibraryEffect.Uploaded -> showToast(getString(R.string.library_uploaded))
            LibraryEffect.BookDeleted -> showToast(getString(R.string.library_deleted))
            LibraryEffect.Saved -> showToast(getString(R.string.library_saved))
            LibraryEffect.Imported -> showToast(getString(R.string.import_add_success))
            LibraryEffect.AlreadyPresent -> showToast(getString(R.string.library_already_present))
            LibraryEffect.OriginalConflict -> showToast(getString(R.string.library_original_conflict))
            LibraryEffect.ImportBusy -> showToast(getString(R.string.library_import_busy))
            LibraryEffect.SourceNeeded -> showToast(getString(R.string.library_source_needed))
            LibraryEffect.LinkRejected -> showToast(getString(R.string.library_link_rejected))
            is LibraryEffect.Open -> if (effect.sessionId == viewModel.uiState.value.sessionId) {
                TheRouter.build(KeyCode.Book.DETAIL_PATH)
                    .withInt("from", FROM_SEARCH)
                    .withObject("data", effect.book)
                    .navigation(this)
            }
            is LibraryEffect.AccessChanged -> showToast(
                getString(if (effect.enabled) R.string.library_granted else R.string.library_revoked)
            )
            is LibraryEffect.Merge -> showToast(when (val notice = effect.notice) {
                is ImportNotice.MergeAppended -> getString(R.string.import_merge_appended, notice.appendedChapters)
                ImportNotice.MergeEquivalent -> getString(R.string.import_merge_equivalent)
                ImportNotice.MergeDiverged -> getString(R.string.import_merge_diverged)
                ImportNotice.MergeTargetNotLocal -> getString(R.string.import_merge_target_network)
                ImportNotice.MergeEntryMissing -> getString(R.string.import_merge_entry_gone)
            })
            is LibraryEffect.Failure -> {
                val message = when (val cause = effect.cause) {
                    is LibraryIntegrityException -> getString(R.string.library_integrity_error)
                    is UnsupportedDocument -> getString(R.string.library_unsupported)
                    is EpubSizeLimitException -> getString(R.string.library_epub_too_large)
                    is InvalidDocumentSize -> getString(R.string.library_invalid_size)
                    else -> cause.userMessage().ifBlank { getString(R.string.library_failure) }
                }
                reportFailure(TAG, effect.cause, message) { showToast(it) }
            }
        }
    }
}

@Composable
private fun LibrarySyncScreen(
    state: LibrarySyncState,
    send: (LibraryIntent) -> Unit,
    onLogin: () -> Unit,
    onSources: (() -> Unit)?,
    onUpload: () -> Unit,
    onSave: (LibraryBook) -> Unit,
    onProgress: (LibraryBook) -> Unit,
) {
    if (state.userId <= 0) {
        EmptyState(
            Icons.Outlined.CloudSync, stringResource(R.string.library_sign_in), Modifier.fillMaxSize(),
            hint = stringResource(R.string.library_optional),
            actionText = stringResource(R.string.library_login), onAction = onLogin,
        )
        return
    }
    state.discussion?.let {
        LibraryDiscussion(state, it, send)
        return
    }
    val ready = !state.busy && !state.failed
    var showLinks by remember(state.sessionId) { mutableStateOf(false) }
    var link by remember(state.sessionId) { mutableStateOf<ShelfLink?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(CommonUiTokens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (onSources != null) {
                    OutlinedButton(onClick = onSources, enabled = !state.busy) {
                        Text(stringResource(R.string.library_sources))
                    }
                }
                TextButton(onClick = { send(LibraryIntent.Refresh) }, enabled = !state.busy) {
                    Text(stringResource(R.string.refresh))
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.failed) {
            item { EmptyState(Icons.Outlined.CloudSync, stringResource(R.string.library_failure), Modifier.fillMaxWidth()) }
            return@LazyColumn
        }
        item {
            Text(stringResource(R.string.library_upload_hint), style = MaterialTheme.typography.bodyMedium)
            FlowRow {
                Button(onClick = onUpload, enabled = ready) { Text(stringResource(R.string.library_upload)) }
                if (state.links.isNotEmpty()) {
                    TextButton(onClick = { showLinks = !showLinks }, enabled = ready) {
                        Text(stringResource(if (showLinks) R.string.library_hide_links else R.string.library_show_links))
                    }
                }
            }
        }
        if (showLinks) {
            item { Text(stringResource(R.string.library_link_hint), style = MaterialTheme.typography.bodySmall) }
            items(state.links, key = { "link-${it.url}" }) { row ->
                CommonItemCard(Modifier.fillMaxWidth(), enabled = ready, onClick = { link = row }) {
                    Column {
                        Text(row.title, style = MaterialTheme.typography.titleMedium)
                        Text(row.tag, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item { SectionLabel(stringResource(R.string.library_count, state.books.size)) }
        items(state.books, key = { it.id }) { book -> LibraryBookRow(book, ready, send, onSave, onProgress) }
        if (!state.busy && state.books.isEmpty()) {
            item { EmptyState(Icons.Outlined.CloudSync, stringResource(R.string.library_empty), Modifier.fillMaxWidth()) }
        }
    }
    link?.let { selected ->
        AlertDialog(
            onDismissRequest = { link = null },
            title = { Text(selected.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.library_link_detail, selected.author, selected.tag, selected.url))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    link = null
                    send(LibraryIntent.UploadLink(selected))
                }) { Text(stringResource(R.string.library_upload_link)) }
            },
            dismissButton = { TextButton(onClick = { link = null }) { Text(stringResource(CommonR.string.cancel)) } },
        )
    }
    state.duplicate?.let {
        DuplicateDispositionDialog(
            detected = it,
            onKeepBoth = { send(LibraryIntent.Resolve(it, DuplicateResolution.KEEP_BOTH)) },
            onMerge = { send(LibraryIntent.Resolve(it, DuplicateResolution.MERGE)) },
            onOverwrite = { send(LibraryIntent.Resolve(it, DuplicateResolution.OVERWRITE)) },
            onCancel = { send(LibraryIntent.Resolve(it, DuplicateResolution.CANCEL)) },
        )
    }
}

@Composable
internal fun LibraryBookRow(
    book: LibraryBook,
    ready: Boolean,
    send: (LibraryIntent) -> Unit,
    onSave: (LibraryBook) -> Unit,
    onProgress: (LibraryBook) -> Unit,
) {
    CommonItemCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            Text(book.title, style = MaterialTheme.typography.titleMedium)
            val type = if (book.format == "network") stringResource(R.string.import_duplicate_source_network)
                else stringResource(R.string.library_format, book.format.uppercase(), formatSize(book.size))
            val owner = stringResource(if (book.owned) R.string.library_owned else R.string.library_guest)
            Text(stringResource(R.string.library_info, type, book.author, owner), style = MaterialTheme.typography.bodySmall)
            if (book.format == "network") {
                Text(stringResource(R.string.library_origin, book.sourceTag, book.url), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow {
                if (book.format == "network") {
                    TextButton(onClick = { send(LibraryIntent.OpenLink(book)) }, enabled = ready) {
                        Text(stringResource(R.string.library_open_link))
                    }
                } else if (book.format in setOf("txt", "epub", "pdf")) {
                    if (book.format != "pdf") {
                        TextButton(onClick = { send(LibraryIntent.Restore(book)) }, enabled = ready) {
                            Text(stringResource(R.string.library_import))
                        }
                    }
                    TextButton(onClick = { onSave(book) }, enabled = ready) {
                        Text(stringResource(R.string.library_save))
                    }
                }
                if (book.supportsProgress()) {
                    TextButton(onClick = { onProgress(book) }, enabled = ready) {
                        Text(stringResource(R.string.library_sync_progress))
                    }
                }
                TextButton(onClick = { send(LibraryIntent.Discuss(book)) }, enabled = ready) {
                    Text(stringResource(if (book.owned) R.string.library_manage else R.string.library_discuss))
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun LibrarySyncPreview() {
    AppPreview { LibrarySyncScreen(LibrarySyncState(userId = 1), {}, {}, {}, {}, {}, {}) }
}
