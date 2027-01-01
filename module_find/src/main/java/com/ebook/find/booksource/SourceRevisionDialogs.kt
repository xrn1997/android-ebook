package com.ebook.find.booksource

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.ebook.api.library.LibrarySource
import com.ebook.common.R as CommonR
import com.ebook.find.R

@Composable
internal fun ServerSourceActions(head: LibrarySource, enabled: Boolean, send: (SourceSyncIntent) -> Unit) {
    var menu by remember(head) { mutableStateOf(false) }
    var history by remember(head) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }, enabled = enabled) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.source_sync_more, head.name))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.source_sync_history)) },
                enabled = enabled && head.revision > 1L,
                onClick = {
                    menu = false
                    history = true
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.source_sync_delete), color = MaterialTheme.colorScheme.error) },
                enabled = enabled,
                onClick = {
                    menu = false
                    send(SourceSyncIntent.RequestDelete(head))
                },
            )
        }
    }
    if (history) {
        AlertDialog(
            onDismissRequest = { history = false },
            title = { Text(stringResource(R.string.source_sync_history)) },
            text = {
                LazyColumn {
                    item { Text(stringResource(R.string.source_sync_current, head.name, head.revision)) }
                    // 版本从 1 连续递增。选中时才请求一条原文，滚动列表不拉取规则。
                    items((head.revision - 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) { index ->
                        val revision = head.revision - 1L - index
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = enabled,
                            onClick = {
                                history = false
                                send(SourceSyncIntent.PreviewRevision(head, revision))
                            },
                        ) {
                            Text(stringResource(R.string.source_sync_history_preview, revision))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { history = false }) { Text(stringResource(CommonR.string.cancel)) }
            },
        )
    }
}

@Composable
internal fun RevisionPreview(change: SourceChange.Revision, cancel: () -> Unit, confirm: () -> Unit) {
    val old = change.historical
    var expanded by remember(old) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.source_sync_history_preview, old.revision)) },
        text = {
            LazyColumn {
                item {
                    Text(stringResource(R.string.source_sync_current, change.head.name, change.head.revision))
                    ImportPreviewRow(change.preview, showOverwrite = false)
                    if (change.unchanged) {
                        Text(stringResource(R.string.source_sync_same))
                    } else {
                        Text(stringResource(R.string.source_sync_history_restore))
                    }
                    Text(stringResource(R.string.source_sync_history_risk), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(stringResource(if (expanded) R.string.source_sync_hide_raw else R.string.source_sync_show_raw))
                    }
                }
                if (expanded) {
                    val raw = old.ruleJson.orEmpty()
                    // 单行规则可能有 1 MiB，分段排版并避免拆开 UTF-16 代理对。
                    fun boundary(i: Int): Int {
                        val offset = (i * 2048).coerceAtMost(raw.length)
                        return if (offset > 0 && raw.getOrNull(offset)?.isLowSurrogate() == true) offset - 1 else offset
                    }
                    items((raw.length + 2047) / 2048) { index ->
                        Text(
                            raw.substring(boundary(index), boundary(index + 1)),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = confirm, enabled = change.preview.isValid && !change.unchanged) {
                Text(stringResource(R.string.source_sync_publish))
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(CommonR.string.cancel)) } },
    )
}

@Composable
internal fun DeleteSourceDialog(head: LibrarySource, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.source_sync_delete)) },
        text = {
            LazyColumn {
                item { Text(stringResource(R.string.source_sync_delete_hint, head.name, head.revision, head.tag)) }
            }
        },
        confirmButton = {
            TextButton(onClick = confirm) {
                Text(stringResource(R.string.source_sync_delete_all), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(CommonR.string.cancel)) } },
    )
}
