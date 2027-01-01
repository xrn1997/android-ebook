package com.ebook.find.booksource

import androidx.lifecycle.viewModelScope
import com.ebook.api.library.LibraryRevisions
import com.ebook.api.library.LibrarySource
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.analyze.source.BookSourceItem
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInPage
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SourceSyncState(
    val local: List<BookSourceItem> = emptyList(),
    val remote: List<LibrarySource> = emptyList(),
    val busy: Boolean = false,
    val failed: Boolean = false,
    val pending: SourceChange.Pending? = null,
    val batchDone: Int? = null,
) : UiState {
    val versions = remote.associateBy { it.tag }
    val missingTags = local.map { it.rule.url }.filterNot { it in versions }
}

sealed interface SourceSyncIntent : UiIntent {
    data object Refresh : SourceSyncIntent
    data object UploadMissing : SourceSyncIntent
    data object StopBatch : SourceSyncIntent
    data class Upload(val tag: String) : SourceSyncIntent
    data class Download(val item: LibrarySource) : SourceSyncIntent
    data class PreviewRevision(val head: LibrarySource, val revision: Long) : SourceSyncIntent
    data class RequestDelete(val head: LibrarySource) : SourceSyncIntent
    data class Confirm(val expected: SourceChange.Pending) : SourceSyncIntent
    data object Cancel : SourceSyncIntent
}

sealed interface SourceSyncEffect : UiEffect {
    data object Close : SourceSyncEffect
    data object Same : SourceSyncEffect
    data object Changed : SourceSyncEffect
    data object Invalid : SourceSyncEffect
    data object TooLarge : SourceSyncEffect
    data object Done : SourceSyncEffect
    data object Published : SourceSyncEffect
    data object Deleted : SourceSyncEffect
    data object Stopped : SourceSyncEffect
    data class Batch(val result: SourceBatchResult) : SourceSyncEffect
    data class Failure(val cause: Throwable) : SourceSyncEffect
}

@HiltViewModel
class SourceSyncViewModel @Inject constructor(
    sessions: SessionReader,
    private val catalog: SourceCatalog,
    private val api: LibraryRevisions,
    private val plan: SourceSyncPlan,
) : MviViewModel<SourceSyncState, SourceSyncIntent, SourceSyncEffect>(SourceSyncState()) {
    private val page = SignedInPage(viewModelScope, sessions)
    private var work: Job? = null

    @Volatile
    private var stopping = false

    override fun onFirstLoad() {
        page.closeOnChange {
            setState { SourceSyncState() }
            sendEffect(SourceSyncEffect.Close)
        }
        handleIntent(SourceSyncIntent.Refresh)
    }

    override fun handleIntent(intent: SourceSyncIntent) {
        if (!page.isCurrent()) return
        if (intent == SourceSyncIntent.StopBatch && currentState.batchDone != null && !stopping) {
            val batch = work ?: return
            stopping = true
            setState { copy(batchDone = null) }
            viewModelScope.launch {
                try {
                    batch.cancelAndJoin()
                } finally {
                    stopping = false
                }
                if (page.isCurrent()) {
                    sendEffect(SourceSyncEffect.Stopped)
                    handleIntent(SourceSyncIntent.Refresh)
                }
            }
            return
        }
        if (currentState.busy) return
        when (intent) {
            SourceSyncIntent.StopBatch -> Unit
            SourceSyncIntent.Cancel -> setState { copy(pending = null) }
            SourceSyncIntent.Refresh -> runAction { refresh() }
            SourceSyncIntent.UploadMissing -> if (currentState.missingTags.isNotEmpty()) {
                val tags = currentState.missingTags
                runAction { preview { plan.prepareMissing(tags) } }
            }
            is SourceSyncIntent.Upload -> runAction {
                val remote = currentState.versions[intent.tag]
                preview { plan.prepareUpload(intent.tag, remote) }
            }
            is SourceSyncIntent.Download -> runAction { preview { plan.prepareDownload(intent.item) } }
            is SourceSyncIntent.PreviewRevision -> if (currentState.versions[intent.head.tag] == intent.head) {
                runAction { preview { plan.prepareRevision(intent.head, intent.revision) } }
            }
            is SourceSyncIntent.RequestDelete -> if (currentState.versions[intent.head.tag] == intent.head) {
                setState { copy(pending = SourceChange.Delete(intent.head)) }
            }
            is SourceSyncIntent.Confirm -> {
                // 仅消费当前弹层对应的那次预览，过期的回调不能确认后来的操作。
                if (intent.expected === currentState.pending) runAction { confirm(intent.expected) }
            }
        }
    }

    private fun runAction(block: suspend () -> Unit) {
        setState { copy(pending = null, busy = true) }
        work = page.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                page.ensureCurrent()
                sendEffect(SourceSyncEffect.Failure(e))
                val code = (e as? CoroutineAdapter.ApiException)?.code
                // 关联网络书阻止删除时清单仍可用。版本冲突和普通错误都留出主动刷新入口。
                if (code != "A0412") setState { copy(failed = true) }
            } finally {
                if (page.isCurrent()) setState { copy(busy = false, batchDone = null) }
            }
        }
    }

    private suspend fun confirm(change: SourceChange.Pending) {
        val result = withContext(Dispatchers.IO) {
            page.ensureCurrent()
            when (change) {
                is SourceChange.Missing -> {
                    setState { copy(batchDone = 0) }
                    val outcome = plan.uploadMissing(change, page::isCurrent) { done ->
                        if (page.isCurrent() && !stopping) setState { copy(batchDone = done) }
                    }
                    SourceSyncEffect.Batch(outcome)
                }
                is SourceChange.Upload ->
                    if (plan.upload(change, page::isCurrent)) SourceSyncEffect.Done else SourceSyncEffect.Changed
                is SourceChange.Download ->
                    if (plan.restore(change, page::isCurrent)) SourceSyncEffect.Done else SourceSyncEffect.Changed
                is SourceChange.Revision ->
                    if (plan.publishRevision(change, page::isCurrent)) SourceSyncEffect.Published else SourceSyncEffect.Changed
                is SourceChange.Delete -> {
                    plan.delete(change, page::isCurrent)
                    SourceSyncEffect.Deleted
                }
            }
        }
        page.ensureCurrent()
        setState { copy(batchDone = null) }
        sendEffect(result)
        refresh()
    }

    private suspend fun preview(prepare: suspend () -> SourceChange) {
        val change = withContext(Dispatchers.IO) { prepare() }
        page.ensureCurrent()
        when (change) {
            is SourceChange.Pending -> setState { copy(pending = change) }
            SourceChange.Same -> sendEffect(SourceSyncEffect.Same)
            SourceChange.Invalid -> sendEffect(SourceSyncEffect.Invalid)
            SourceChange.Changed -> {
                sendEffect(SourceSyncEffect.Changed)
                refresh()
            }
            SourceChange.TooLarge -> sendEffect(SourceSyncEffect.TooLarge)
        }
    }

    private suspend fun refresh() {
        val remote = api.sources()
        val local = catalog.observeSources().first()
        page.ensureCurrent()
        setState { copy(remote = remote, local = local, failed = false) }
    }
}
