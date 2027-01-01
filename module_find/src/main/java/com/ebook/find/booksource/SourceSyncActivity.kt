package com.ebook.find.booksource

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.ebook.api.entity.SourceFormat
import com.ebook.api.library.LibraryIntegrityException
import com.ebook.api.library.libraryDialect
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.R as CommonR
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.SectionLabel
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.util.reportFailure
import com.ebook.common.util.userMessage
import com.ebook.find.R
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Find.SOURCE_SYNC_PATH)
class SourceSyncActivity :
    BaseMviComposeActivity<SourceSyncState, SourceSyncIntent, SourceSyncEffect, SourceSyncViewModel>() {
    override val viewModel: SourceSyncViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.source_sync)
    }

    @Composable
    override fun PageContent(state: SourceSyncState) {
        SourceSyncScreen(state) { viewModel.dispatch(it) }
    }

    override suspend fun handleEffect(effect: SourceSyncEffect) {
        when (effect) {
            SourceSyncEffect.Close -> finish()
            SourceSyncEffect.Same -> showToast(getString(R.string.source_sync_same))
            SourceSyncEffect.Changed -> showToast(getString(R.string.source_sync_changed))
            SourceSyncEffect.Invalid -> showToast(getString(R.string.source_sync_invalid))
            SourceSyncEffect.TooLarge -> showToast(getString(R.string.source_sync_large))
            SourceSyncEffect.Done -> showToast(getString(R.string.source_sync_done))
            SourceSyncEffect.Published -> showToast(getString(R.string.source_sync_published))
            SourceSyncEffect.Deleted -> showToast(getString(R.string.source_sync_deleted))
            SourceSyncEffect.Stopped -> showToast(getString(R.string.source_sync_stopped))
            is SourceSyncEffect.Batch -> {
                val result = effect.result
                val message = buildString {
                    append(getString(R.string.source_sync_summary, result.uploaded, result.skipped, result.failed))
                    if (result.changed > 0) append(getString(R.string.source_sync_batch_changed, result.changed))
                    if (result.failed > 0) append(getString(R.string.source_sync_retry))
                }
                val cause = result.firstFailure
                if (cause == null) showToast(message)
                else reportFailure(TAG, cause, message) { showToast(it) }
            }
            is SourceSyncEffect.Failure -> {
                val cause = effect.cause
                val message = when {
                    cause is LibraryIntegrityException -> getString(R.string.source_sync_invalid)
                    cause is CoroutineAdapter.ApiException && cause.code == "A0412" ->
                        getString(R.string.source_sync_linked)
                    cause is CoroutineAdapter.ApiException && cause.code in setOf("A0404", "A0409") ->
                        getString(R.string.source_sync_changed)
                    else -> cause.userMessage().ifBlank { getString(R.string.source_sync_failed) }
                }
                reportFailure(TAG, cause, message) { showToast(it) }
            }
        }
    }
}

@Composable
private fun SourceSyncScreen(state: SourceSyncState, send: (SourceSyncIntent) -> Unit) {
    val retry = { send(SourceSyncIntent.Refresh) }
    val cancel = { send(SourceSyncIntent.Cancel) }
    val confirm: () -> Unit = { state.pending?.let { send(SourceSyncIntent.Confirm(it)) } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(CommonUiTokens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
    ) {
        item {
            Text(stringResource(R.string.source_sync_hint), style = MaterialTheme.typography.bodyMedium)
            if (!state.failed && state.missingTags.isNotEmpty() && state.batchDone == null) {
                Button(onClick = { send(SourceSyncIntent.UploadMissing) }, enabled = !state.busy) {
                    Text(stringResource(R.string.source_sync_missing, state.missingTags.size))
                }
            }
            state.batchDone?.let { done ->
                Text(stringResource(R.string.source_sync_progress, done, state.missingTags.size))
                TextButton(onClick = { send(SourceSyncIntent.StopBatch) }) {
                    Text(stringResource(R.string.source_sync_stop))
                }
            }
            TextButton(onClick = retry, enabled = !state.busy) {
                Text(stringResource(R.string.source_sync_refresh))
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.failed) {
            item { EmptyState(Icons.Outlined.Source, stringResource(R.string.source_sync_failed), Modifier.fillMaxWidth()) }
        } else {
            item { SectionLabel(stringResource(R.string.source_sync_remote, state.remote.size)) }
            items(state.remote, key = { "remote-${it.id}" }) { source ->
                SyncSourceRow(
                    source.name, source.tag, source.dialect == SourceFormat.SCRIPT.libraryDialect, source.revision,
                    R.string.source_sync_preview, !state.busy,
                    trailing = { ServerSourceActions(source, !state.busy, send) },
                ) { send(SourceSyncIntent.Download(source)) }
            }
            item { SectionLabel(stringResource(R.string.source_sync_local, state.local.size)) }
            items(state.local, key = { "local-${it.rule.url}" }) { source ->
                SyncSourceRow(
                    source.rule.name, source.rule.url, source.format == SourceFormat.SCRIPT,
                    state.versions[source.rule.url]?.revision, R.string.source_sync_upload, !state.busy,
                ) { send(SourceSyncIntent.Upload(source.rule.url)) }
            }
            if (!state.busy && state.local.isEmpty() && state.remote.isEmpty()) {
                item {
                    EmptyState(
                        Icons.Outlined.Source, stringResource(R.string.no_book_source_title),
                        Modifier.fillMaxWidth(), hint = stringResource(R.string.no_book_source_guidance),
                    )
                }
            }
        }
    }
    when (val pending = state.pending) {
        is SourceChange.Download -> ImportPreviewSheet(listOf(pending.preview), cancel, confirm)
        is SourceChange.Revision -> RevisionPreview(pending, cancel, confirm)
        is SourceChange.Delete -> DeleteSourceDialog(pending.head, cancel, confirm)
        is SourceChange.Missing -> AlertDialog(
            onDismissRequest = cancel,
            title = { Text(stringResource(R.string.source_sync_missing, pending.tags.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)) {
                    Text(stringResource(R.string.source_sync_add_only))
                    Text(stringResource(R.string.source_sync_sensitive), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = confirm) { Text(stringResource(R.string.source_sync_upload)) }
            },
            dismissButton = { TextButton(onClick = cancel) { Text(stringResource(CommonR.string.cancel)) } },
        )
        is SourceChange.Upload -> AlertDialog(
            onDismissRequest = cancel,
            title = { Text(pending.definition.displayName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)) {
                    Text(pending.definition.sourceUrl)
                    Text(stringResource(R.string.source_sync_sensitive))
                    if (pending.revision > 0) {
                        Text(
                            stringResource(R.string.source_sync_replace, pending.revision),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = confirm) { Text(stringResource(R.string.source_sync_upload)) }
            },
            dismissButton = { TextButton(onClick = cancel) { Text(stringResource(CommonR.string.cancel)) } },
        )
        null -> Unit
    }
}

@Composable
private fun SyncSourceRow(
    title: String,
    tag: String,
    script: Boolean,
    revision: Long?,
    action: Int,
    enabled: Boolean,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    CommonItemCard(modifier = Modifier.fillMaxWidth()) {
        Row {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(tag, style = MaterialTheme.typography.bodySmall)
                val format = stringResource(if (script) R.string.book_source_script_badge else R.string.source_sync_native)
                Text(
                    if (revision == null) format else stringResource(R.string.source_sync_version, format, revision),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            TextButton(onClick = onClick, enabled = enabled) { Text(stringResource(action)) }
            trailing()
        }
    }
}

@PreviewLightDark
@Composable
private fun SourceSyncPreview() {
    AppPreview { SourceSyncScreen(SourceSyncState()) {} }
}
