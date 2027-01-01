package com.ebook.book.importer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.ebook.book.R
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.util.formatSize
import com.ebook.common.util.reportFailure
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.ui.LoadingView
import dagger.hilt.android.AndroidEntryPoint
import java.io.File

@AndroidEntryPoint
class ImportBookActivity : BaseMviComposeActivity<
    BookImportState,
    BookImportIntent,
    BookImportEffect,
    BookImportViewModel,
    >() {

    override val viewModel: BookImportViewModel by viewModels()

    private var showImportError by mutableStateOf(false)

    override fun showBackButton(): Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.local_file)
    }

    override suspend fun handleEffect(effect: BookImportEffect) {
        when (effect) {
            BookImportEffect.Empty -> showToast(getString(R.string.import_no_local_book))
            is BookImportEffect.ScanFailed ->
                reportFailure(TAG, effect.cause, getString(R.string.import_scan_failed)) { showToast(it) }
            is BookImportEffect.Merge -> showToast(mergeNoticeText(effect.notice))
            is BookImportEffect.Finished -> with(effect.outcome) {
                if (failCount > 0) {
                    showImportError = true
                    showToast(getString(R.string.import_result_format, successCount, failCount))
                } else if (successCount > 0) {
                    showToast(getString(R.string.import_add_success))
                }
            }
        }
    }

    @Composable
    override fun PageContent(state: BookImportState) {
        ImportBookScreen(state, viewModel::dispatch)
        if (showImportError) ImportErrorDialog { showImportError = false }
    }
}

@Composable
internal fun ImportBookScreen(state: BookImportState, send: (BookImportIntent) -> Unit) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
        ) {
            // 文件列表：12dp 圆角条目卡，页面边距/条目间距走共享 tokens
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = CommonUiTokens.pagePadding,
                    end = CommonUiTokens.pagePadding,
                    top = CommonUiTokens.listSpacing,
                    bottom = CommonUiTokens.listSpacing
                ),
                verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing)
            ) {
                items(state.books, key = { it.absolutePath }) { file ->
                    ImportBookItem(
                        file = file,
                        canCheck = !state.scanning,
                        checked = file in state.selected,
                        onToggle = { send(BookImportIntent.Select(file, it)) },
                    )
                }
            }

            // 底栏：左侧「加入书架」（有选中项时）、右侧扫描/停止扫描
            BottomBar(state, send)
        }

        val duplicate = state.duplicateState as? ImportDuplicateState.Detected
        val progress = state.progress
        LoadingView(
            visible = progress.running && duplicate == null,
            modifier = Modifier.fillMaxSize(),
            txt = if (progress.done > 0) {
                stringResource(R.string.importing_progress, progress.done, progress.total)
            } else {
                stringResource(R.string.import_adding)
            },
        )
        if (duplicate != null) {
            DuplicateDispositionDialog(duplicate) { send(BookImportIntent.Resolve(duplicate, it)) }
        }
    }
}

@Composable
private fun ImportErrorDialog(dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.import_add_failed_title)) },
        text = { Text(stringResource(R.string.import_add_failed)) },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.confirm)) }
        },
    )
}

private fun Context.canScanBooks() =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
    else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

@Composable
private fun scanAction(onScan: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var explain by rememberSaveable { mutableStateOf(false) }
    val read = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onScan() else explain = true
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // 设置页允许授权后仍返回 RESULT_CANCELED。
        if (context.canScanBooks()) onScan()
    }
    if (explain) FilesPermissionDialog { confirmed ->
        explain = false
        if (confirmed) context.openFileSettings(settings::launch)
    }
    return {
        when {
            context.canScanBooks() -> onScan()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> explain = true
            else -> read.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
}

private fun Context.openFileSettings(launch: (Intent) -> Unit) {
    val app = "package:$packageName".toUri()
    val pages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
    } else listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))

    for ((index, page) in pages.withIndex()) {
        try {
            launch(page)
            return
        } catch (e: RuntimeException) {
            if (index < pages.lastIndex) continue
            reportFailure("ImportBook", e, getString(R.string.import_settings_unavailable)) {
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun FilesPermissionDialog(onDecision: (Boolean) -> Unit) {
    val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        R.string.import_android11_files_permission
    } else R.string.import_permission_forward
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        title = { Text(stringResource(R.string.import_android11_files_permission_title)) },
        text = { Text(stringResource(message)) },
        confirmButton = {
            TextButton(onClick = { onDecision(true) }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(false) }) { Text(stringResource(com.ebook.common.R.string.cancel)) }
        },
    )
}

/** 覆盖可能移除多本书。展示全部命中，让用户明确选择，默认操作是共存。 */
@Composable
internal fun DuplicateDispositionDialog(
    detected: ImportDuplicateState.Detected,
    onDecision: (DuplicateResolution) -> Unit,
) {
    val canMerge = DuplicateResolution.MERGE in detected.available
    AlertDialog(
        onDismissRequest = { },
        title = { Text(stringResource(R.string.import_duplicate_title)) },
        text = {
            val scroll = key(detected) { rememberScrollState() }
            Column(Modifier.verticalScroll(scroll)) {
                Text(
                    text = stringResource(R.string.import_duplicate_summary, detected.meta.title),
                    style = MaterialTheme.typography.bodyMedium,
                )
                detected.matches.forEach { match ->
                    Text(
                        text = stringResource(
                            R.string.import_duplicate_match_item,
                            match.title,
                            match.author,
                            stringResource(
                                if (match.isLocal) R.string.import_duplicate_source_local
                                else R.string.import_duplicate_source_network
                            ),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(
                        if (canMerge) R.string.import_duplicate_merge_desc
                        else R.string.import_duplicate_no_merge_desc
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.import_duplicate_overwrite_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDecision(DuplicateResolution.KEEP_BOTH) }) {
                Text(stringResource(R.string.import_duplicate_keep_both))
            }
        },
        dismissButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (canMerge) {
                    TextButton(onClick = { onDecision(DuplicateResolution.MERGE) }) {
                        Text(stringResource(R.string.import_duplicate_merge))
                    }
                }
                TextButton(onClick = { onDecision(DuplicateResolution.OVERWRITE) }) {
                    Text(
                        text = stringResource(R.string.import_duplicate_overwrite),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                TextButton(onClick = { onDecision(DuplicateResolution.CANCEL) }) {
                    Text(stringResource(com.ebook.common.R.string.cancel))
                }
            }
        }
    )
}

/**
 * 导入页底栏：左侧「加入书架」（有选中项时）、右侧扫描/停止扫描/扫描结果计数。
 *
 * 无选中项时扫描区占满全宽居中；有选中项时两区并排各占一半。
 */
@Composable
private fun BottomBar(state: BookImportState, send: (BookImportIntent) -> Unit) {
    val scanning = state.scanning
    val startScan = scanAction { send(BookImportIntent.SearchLocalBooks) }
    val books = state.books
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CommonUiTokens.pagePadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左侧「加入书架」：仅选中项时显示
            if (state.selected.isNotEmpty()) {
                Button(
                    onClick = { send(BookImportIntent.ImportBooks) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.add_book))
                }
            }

            // 右侧扫描区（无选中项时占满全宽居中）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        onClick = { if (scanning) send(BookImportIntent.CancelScan) else startScan() }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (scanning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.scan_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                } else if (books.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.import_file_count,
                            books.size
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                } else {
                    Text(
                        text = stringResource(R.string.scan),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportBookItem(
    file: File,
    canCheck: Boolean,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    CommonItemCard(
        onClick = { onToggle(!checked) },
        enabled = canCheck,
        shadowElevation = 0.dp,
        // 书源条目密度高，比默认 12dp 更紧
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                modifier = Modifier
                    .padding(horizontal = 7.dp)
                    .size(36.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = file.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = formatSize(file.length()),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    text = file.absolutePath.replace(
                        Environment.getExternalStorageDirectory().absolutePath,
                        stringResource(R.string.storage_space)
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (canCheck) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = onToggle,
                    modifier = Modifier.padding(start = 10.dp, end = 7.dp)
                )
            } else {
                Spacer(modifier = Modifier.width(34.dp))
            }
        }
    }
}

private class ImportPreview : PreviewParameterProvider<BookImportState> {
    private val files = sampleLocalBookFiles()
    private val ready = BookImportState(books = files)
    private val selected = ready.copy(selected = files.take(2).toSet())

    override val values = sequenceOf(
        BookImportState(),
        BookImportState(scanning = true),
        ready,
        selected,
        selected.copy(progress = ImportBatchProgress(true, 0, 2)),
        selected.copy(progress = ImportBatchProgress(true, 1, 2)),
        selected.copy(duplicateState = sampleImportDuplicate()),
        selected.copy(duplicateState = sampleImportDuplicate(hasLocalMatch = false)),
    )
}

@Preview(showBackground = true)
@Composable
private fun ImportBookScreenPreview(@PreviewParameter(ImportPreview::class) state: BookImportState) {
    AppPreview { ImportBookScreen(state) {} }
}

@PreviewLightDark
@Composable
private fun FilesPermissionPreview() {
    AppPreview { FilesPermissionDialog {} }
}

@PreviewLightDark
@Composable
private fun ImportErrorPreview() {
    AppPreview { ImportErrorDialog {} }
}

@PreviewLightDark
@Composable
private fun ImportBookItemPreview() {
    val file = sampleLocalBookFiles().first()
    val longNameFile = File("$SAMPLE_LOCAL_STORAGE_ROOT/download/一部书名长得该被省略掉的本地文本文件示例.txt")
    AppPreview {
        Column(
            modifier = Modifier.padding(CommonUiTokens.pagePadding),
            verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
        ) {
            // 扫描中/还没扫完：不给勾选框，整卡点不动
            ImportBookItem(file = file, canCheck = false, checked = false, onToggle = {})
            ImportBookItem(file = file, canCheck = true, checked = false, onToggle = {})
            ImportBookItem(file = file, canCheck = true, checked = true, onToggle = {})
            ImportBookItem(file = longNameFile, canCheck = true, checked = false, onToggle = {})
        }
    }
}

internal fun Context.mergeNoticeText(notice: ImportNotice): String = when (notice) {
    is ImportNotice.MergeAppended -> getString(R.string.import_merge_appended, notice.appendedChapters)
    ImportNotice.MergeEquivalent -> getString(R.string.import_merge_equivalent)
    ImportNotice.MergeDiverged -> getString(R.string.import_merge_diverged)
    ImportNotice.MergeTargetNotLocal -> getString(R.string.import_merge_target_network)
    ImportNotice.MergeEntryMissing -> getString(R.string.import_merge_entry_gone)
    ImportNotice.MergeProtected -> getString(R.string.import_merge_protected)
}
