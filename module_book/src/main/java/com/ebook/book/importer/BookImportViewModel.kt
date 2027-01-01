package com.ebook.book.importer

import android.os.Environment
import androidx.lifecycle.viewModelScope
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class BookImportState(
    val books: List<File> = emptyList(),
    val scanning: Boolean = false,
    val selected: Set<File> = emptySet(),
    val progress: ImportBatchProgress = ImportBatchProgress(running = false, done = 0, total = 0),
    val duplicateState: ImportDuplicateState = ImportDuplicateState.Idle,
) : UiState

sealed interface BookImportIntent : UiIntent {
    data object SearchLocalBooks : BookImportIntent
    data object CancelScan : BookImportIntent
    data class Select(val file: File, val checked: Boolean) : BookImportIntent
    data object ImportBooks : BookImportIntent
    data class Resolve(
        val prompt: ImportDuplicateState.Detected,
        val decision: DuplicateResolution,
    ) : BookImportIntent
}

sealed interface BookImportEffect : UiEffect {
    data class Merge(val notice: ImportNotice) : BookImportEffect
    data class Finished(val outcome: ImportBatchOutcome) : BookImportEffect
    data class ScanFailed(val cause: Throwable) : BookImportEffect
    data object Empty : BookImportEffect
}

/** 扫描与选择跟随页面，导入进度和判重处置跟随进程内的批次。 */
@HiltViewModel
class BookImportViewModel @Inject constructor(
    private val coordinator: LocalImportCoordinator,
) : MviViewModel<BookImportState, BookImportIntent, BookImportEffect>(BookImportState()) {
    @Volatile
    private var cancelScan = false

    init {
        viewModelScope.launch {
            coordinator.progress.collect { setState { copy(progress = it) } }
        }
        viewModelScope.launch {
            coordinator.duplicateState.collect { setState { copy(duplicateState = it) } }
        }
        viewModelScope.launch {
            coordinator.notices.collect { sendEffect(BookImportEffect.Merge(it)) }
        }
        viewModelScope.launch {
            coordinator.batchFinished.collect { sendEffect(BookImportEffect.Finished(it)) }
        }
    }

    override fun handleIntent(intent: BookImportIntent) {
        when (intent) {
            BookImportIntent.SearchLocalBooks -> scan()
            BookImportIntent.CancelScan -> cancelScan = true
            is BookImportIntent.Select -> setState {
                copy(selected = if (intent.checked) selected + intent.file else selected - intent.file)
            }
            BookImportIntent.ImportBooks -> coordinator.submit(currentState.selected.toList())
            is BookImportIntent.Resolve -> coordinator.resolve(intent.prompt, intent.decision)
        }
    }

    private fun scan() {
        if (currentState.scanning) return
        cancelScan = false
        setState { copy(scanning = true, books = emptyList(), selected = emptySet()) }
        viewModelScope.launch {
            try {
                val files = withContext(Dispatchers.IO) {
                    val state = Environment.getExternalStorageState()
                    if (state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY) {
                        ImportScanner.scan(Environment.getExternalStorageDirectory()) { cancelScan || !isActive }
                    } else {
                        emptyList()
                    }
                }
                setState { copy(books = files) }
                if (!cancelScan && files.isEmpty()) sendEffect(BookImportEffect.Empty)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendEffect(BookImportEffect.ScanFailed(e))
            } finally {
                setState { copy(scanning = false) }
            }
        }
    }
}
