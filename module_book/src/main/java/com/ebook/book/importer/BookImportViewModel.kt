package com.ebook.book.importer

import android.os.Environment
import androidx.lifecycle.viewModelScope
import com.ebook.book.R
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.UiText
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** 本地书籍导入页 MVI 状态。 */
data class BookImportState(
    val books: List<File> = emptyList(),
    val importProgress: Int = 0,
    val isImporting: Boolean = false,
    val duplicateState: ImportDuplicateState = ImportDuplicateState.Idle,
) : UiState

/** 本地书籍导入页用户意图。 */
sealed interface BookImportIntent : UiIntent {
    data object SearchLocalBooks : BookImportIntent
    data object CancelScan : BookImportIntent
    data class ImportBooks(val books: List<File>) : BookImportIntent
    data object ResolveKeepBoth : BookImportIntent
    data object ResolveMerge : BookImportIntent
    data object ResolveOverwrite : BookImportIntent
    data object ResolveCancel : BookImportIntent
}

/** 本地书籍导入页一次性副作用。 */
sealed interface BookImportEffect : UiEffect {
    data class ShowToast(val text: UiText) : BookImportEffect
    data class SearchFinished(val empty: Boolean) : BookImportEffect
    data object AddSuccess : BookImportEffect
    data object AddError : BookImportEffect
}

/**
 * 本地书籍导入页 ViewModel——页面侧的薄桥：扫描文件 + 把导入循环的观察转发给 UI。
 */
@HiltViewModel
class BookImportViewModel @Inject constructor(
    private val coordinator: LocalImportCoordinator,
) : MviViewModel<BookImportState, BookImportIntent, BookImportEffect>(BookImportState()) {
    private val importScanner = ImportScanner()

    // 停止扫描
    @Volatile
    private var isCancel: Boolean = false

    init {
        viewModelScope.launch {
            coordinator.progress.collect { progress ->
                setState {
                    copy(
                        importProgress = progress.done,
                        isImporting = progress.running,
                    )
                }
            }
        }
        viewModelScope.launch {
            coordinator.duplicateState.collect { duplicate ->
                setState { copy(duplicateState = duplicate) }
            }
        }
        // 合并/覆盖处置的结果 → Toast（文案资源在 uiEffect 下发）
        viewModelScope.launch {
            coordinator.notices.collect { notice ->
                when (notice) {
                    is ImportNotice.MergeAppended -> sendEffect(
                        BookImportEffect.ShowToast(
                            if (notice.appendedChapters > 0) {
                                UiText.Res(R.string.import_merge_appended, notice.appendedChapters)
                            } else {
                                UiText.Res(R.string.import_merge_equivalent, notice.appendedChapters)
                            }
                        )
                    )
                    ImportNotice.MergeEquivalent ->
                        sendEffect(BookImportEffect.ShowToast(UiText.Res(R.string.import_merge_equivalent)))
                    ImportNotice.MergeDiverged ->
                        sendEffect(BookImportEffect.ShowToast(UiText.Res(R.string.import_merge_diverged)))
                    ImportNotice.MergeTargetNotLocal ->
                        sendEffect(BookImportEffect.ShowToast(UiText.Res(R.string.import_merge_target_network)))
                    ImportNotice.MergeEntryMissing ->
                        sendEffect(BookImportEffect.ShowToast(UiText.Res(R.string.import_merge_entry_gone)))
                }
            }
        }
        // 整批收尾 → 成功事件或失败事件 + 结果文案
        viewModelScope.launch {
            coordinator.batchFinished.collect { outcome ->
                onBatchFinished(outcome)
            }
        }
    }

    override fun handleIntent(intent: BookImportIntent) {
        when (intent) {
            BookImportIntent.SearchLocalBooks -> searchLocationBook()
            BookImportIntent.CancelScan -> isCancel = true
            is BookImportIntent.ImportBooks -> coordinator.submit(intent.books)
            BookImportIntent.ResolveKeepBoth -> coordinator.resolveKeepBoth()
            BookImportIntent.ResolveMerge -> coordinator.resolveMerge()
            BookImportIntent.ResolveOverwrite -> coordinator.resolveOverwrite()
            BookImportIntent.ResolveCancel -> coordinator.resolveCancel()
        }
    }

    private fun onBatchFinished(outcome: ImportBatchOutcome) {
        if (outcome.failCount == 0) {
            sendEffect(BookImportEffect.AddSuccess)
        } else {
            sendEffect(BookImportEffect.AddError)
            sendEffect(
                BookImportEffect.ShowToast(
                    UiText.Res(R.string.import_result_format, outcome.successCount, outcome.failCount)
                )
            )
        }
    }

    /**
     * 扫描本机可导入的书籍文件。
     */
    private fun searchLocationBook() {
        isCancel = false
        setState { copy(books = emptyList()) }
        viewModelScope.launch {
            try {
                val files = withContext(Dispatchers.IO) {
                    if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) {
                        importScanner.scan(Environment.getExternalStorageDirectory()) { isCancel }
                    } else {
                        emptyList()
                    }
                }
                setState { copy(books = files) }
                sendEffect(BookImportEffect.SearchFinished(empty = files.isEmpty()))
            } catch (e: Exception) {
                Logger.e(TAG, "onError: ", e)
            }
        }
    }
}
