package com.ebook.book.importer

import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.repository.ImportMergeResult
import com.ebook.common.repository.ImportReplacement
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.ImportMatch
import com.xrn1997.common.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

enum class DuplicateResolution { KEEP_BOTH, MERGE, OVERWRITE, CANCEL }

sealed class ImportDuplicateState {
    data object Idle : ImportDuplicateState()

    /** 每次询问都有独立身份。同一文件可重复出现，界面须展示全部命中的旧书。 */
    class Detected(
        val meta: ParsedBookMeta,
        val matches: List<ImportMatch>,
    ) : ImportDuplicateState() {
        val available = DuplicateResolution.entries.filter {
            it != DuplicateResolution.MERGE || matches.any(ImportMatch::isLocal)
        }
    }
}

/** 一批导入的收尾结果，供 UI 提示（成功走轻提示，有失败走结果文案） */
data class ImportBatchOutcome(val successCount: Int, val failCount: Int)

internal sealed interface RestoreOutcome {
    data object Busy : RestoreOutcome
    data object Skipped : RestoreOutcome
    data object Imported : RestoreOutcome
    data object AlreadyPresent : RestoreOutcome
    data object OriginalConflict : RestoreOutcome
    data class Merged(val notice: ImportNotice) : RestoreOutcome
}

/** 一批导入的实时进度：[done] 是已处理完的文件数（含失败与跳过） */
data class ImportBatchProgress(val running: Boolean, val done: Int, val total: Int)

/** 正在解析中的一本书：书架据此渲染"解析中"占位行（书架行要等导入结束才落库） */
data class ParsingBook(val id: String, val title: String)

/** 智能合并/覆盖处置的运行结果，文案资源归 UI 层，协调器只发语义事件 */
sealed interface ImportNotice {
    /** 已补入尾部新章。 */
    data class MergeAppended(val appendedChapters: Int) : ImportNotice

    /** 补章成功但没有多出章（两份内容等价） */
    data object MergeEquivalent : ImportNotice

    /** 归一化章名序列分叉，整笔放弃，两本共存 */
    data object MergeDiverged : ImportNotice

    /** 目标不是本地书：正文不在本机，没有可补的载体 */
    data object MergeTargetNotLocal : ImportNotice

    /** 处置期间条目被删（如用户手动清理），合并没有落点 */
    data object MergeEntryMissing : ImportNotice

    data object MergeProtected : ImportNotice
}

/** 导入按进程存活，离开页面后继续处理，重进时可答复尚未完成的判重询问。 */
@Singleton
class LocalImportCoordinator @Inject constructor(
    private val importer: LocalBookImporter,
    private val bookShelfRepository: ShelfRepository,
) {
    /** 自有作用域：批量导入的生命周期与任何页面解耦（进程活着它就活着） */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 同一时刻只允许一批导入：扫描出多份重复文件重复提交没有意义，后到的直接拒绝并留痕 */
    private val running = AtomicBoolean(false)

    private class Pending(val prompt: ImportDuplicateState.Detected) {
        val answer = CompletableDeferred<DuplicateResolution>()
    }

    @Volatile private var pending: Pending? = null

    /** 判重处置状态：UI 收集后弹处置框 */
    private val _duplicateState = MutableStateFlow<ImportDuplicateState>(ImportDuplicateState.Idle)
    val duplicateState: StateFlow<ImportDuplicateState> = _duplicateState.asStateFlow()

    private val _progress = MutableStateFlow(ImportBatchProgress(running = false, done = 0, total = 0))
    val progress: StateFlow<ImportBatchProgress> = _progress.asStateFlow()

    /** 正在解析的书（书架"解析中"行）；以 id 增删，避免同名书互相误删 */
    private val _parsingBooks = MutableStateFlow<List<ParsingBook>>(emptyList())
    val parsingBooks: StateFlow<List<ParsingBook>> = _parsingBooks.asStateFlow()

    /** 处置结果语义事件，文案归 UI 层 */
    val notices = MutableSharedFlow<ImportNotice>(extraBufferCapacity = 8)

    /** 整批收尾事件 */
    val batchFinished = MutableSharedFlow<ImportBatchOutcome>(extraBufferCapacity = 1)

    /**
     * 提交一批待导入文件，在自有作用域里逐个处理。
     *
     * 已有一批在跑时拒绝新批次（记日志、不排队）：并发两批会在判重与书架写侧互相踩，
     * 用户也不会预期"两次点加入书架"变成两批交错。
     */
    fun submit(files: List<File>) {
        if (files.isEmpty()) return
        if (!running.compareAndSet(false, true)) {
            Logger.w(TAG, "已有一批导入在跑，忽略新提交的 ${files.size} 个文件")
            return
        }
        // 入口快照复制：批次在自有作用域里异步遍历，而调用方（导入页）常持 Compose 的
        // SnapshotStateList——所有权在此边界移交，不依赖调用方传不可变集合或 UI 恰好挡住交互
        val batch = files.toList()
        scope.launch {
            try {
                runBatch(batch)
            } finally {
                _progress.value = ImportBatchProgress(running = false, done = 0, total = 0)
                running.set(false)
            }
        }
    }

    /**
     * 下载的原件只在调用方的临时目录里有效。与本地批次争用同一个入口，挂起到处置完成，
     * 处置框和结果只交给发起恢复的调用方，不能与本地批次共享判重门。
     */
    internal suspend fun restore(
        file: File,
        sha256: String,
        choose: suspend (ImportDuplicateState.Detected) -> DuplicateResolution,
    ): RestoreOutcome {
        if (!running.compareAndSet(false, true)) return RestoreOutcome.Busy
        return try {
            importer.withSource(file) { original ->
                when (importer.existingOriginal(original, sha256)) {
                    OriginalMatch.VERIFIED -> RestoreOutcome.AlreadyPresent
                    OriginalMatch.DIFFERENT -> RestoreOutcome.OriginalConflict
                    OriginalMatch.ABSENT -> importWithDuplicateCheck(original, choose)
                }
            }
        } finally {
            running.set(false)
        }
    }

    private suspend fun runBatch(files: List<File>) {
        _progress.value = ImportBatchProgress(running = true, done = 0, total = files.size)
        var successCount = 0
        var failCount = 0
        for ((i, file) in files.withIndex()) {
            try {
                when (val result = importer.withSource(file) { importWithDuplicateCheck(it) }) {
                    RestoreOutcome.Skipped -> Logger.i(TAG, "已跳过导入")
                    is RestoreOutcome.Merged -> {
                        notices.tryEmit(result.notice)
                        successCount++
                    }
                    else -> successCount++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "导入本地书失败（${e.javaClass.simpleName}）")
                failCount++
            }
            _progress.value = _progress.value.copy(done = i + 1)
        }
        batchFinished.tryEmit(ImportBatchOutcome(successCount, failCount))
    }

    /**
     * 导入单个文件。判重和处置结果都只交给发起操作的一方。
     *
     * 顺序是**先导入、后处置**：三种处置都需要新条目已作为一份完整的书存在——补章要读它的
     * 章文件，覆盖要在删旧之前确认新的确实在架。反过来「先删旧再导新」一旦导入抛异常
     * （切不出章节、严格解码失败），旧条目已被删、新条目没进来，用户两头空且只看到一行日志。
     */
    private suspend fun importWithDuplicateCheck(
        original: LocalBookImporter.Original,
        choose: (suspend (ImportDuplicateState.Detected) -> DuplicateResolution)? = null,
    ): RestoreOutcome {
        val meta = original.metadata
        val matches = bookShelfRepository.findImportMatches(meta.commentKey)
        val resolution = if (matches.isEmpty()) {
            DuplicateResolution.KEEP_BOTH
        } else {
            val detected = ImportDuplicateState.Detected(meta, matches)
            val decision = choose?.invoke(detected) ?: awaitDisposition(detected)
            if (decision !in detected.available) return RestoreOutcome.Skipped
            decision
        }
        if (resolution == DuplicateResolution.CANCEL) return RestoreOutcome.Skipped
        currentCoroutineContext().ensureActive()

        val entry = ParsingBook(id = UUID.randomUUID().toString(), title = meta.title)
        _parsingBooks.update { it + entry }
        try {
            val imported = importer.import(original)
            Logger.i(TAG, "导入完成（新书=${imported.added}）")
            currentCoroutineContext().ensureActive()
            if (choose != null && !imported.added) return RestoreOutcome.OriginalConflict
            when (resolution) {
                DuplicateResolution.MERGE -> applyMerge(imported, matches)?.let { return RestoreOutcome.Merged(it) }
                DuplicateResolution.OVERWRITE -> applyOverwrite(ImportReplacement(imported.bookShelf, meta.commentKey), matches)
                DuplicateResolution.KEEP_BOTH -> Unit
            }
        } finally {
            // 成功（书架行已落库、事件已发）与失败（抛给上层计数）都要摘掉占位行；
            // 取消（页面不再可能，但作用域被外部取消时）同样不能把"解析中"留在架上
            _parsingBooks.update { list -> list.filterNot { it.id == entry.id } }
        }
        return RestoreOutcome.Imported
    }

    private suspend fun awaitDisposition(detected: ImportDuplicateState.Detected): DuplicateResolution {
        val request = Pending(detected)
        pending = request
        _duplicateState.value = detected
        return try {
            request.answer.await()
        } finally {
            pending = null
            _duplicateState.value = ImportDuplicateState.Idle
        }
    }

    /** 仅响应明确的合并选择。上次补章失败时，来源可能已经在架，必须排除自身。 */
    private suspend fun applyMerge(
        imported: ImportedBook,
        matches: List<ImportMatch>,
    ): ImportNotice? {
        val source = imported.bookShelf
        val match = matches.firstOrNull { it.isLocal && it.noteUrl != source.noteUrl } ?: return null
        val target = bookShelfRepository.getBookByUrl(match.noteUrl)?.takeIf { it.entryId == match.entryId }
            ?: return ImportNotice.MergeEntryMissing
        return when (val outcome = bookShelfRepository.mergeTailChapters(source, target)) {
            is ImportMergeResult.Merged ->
                if (outcome.appendedChapters > 0) ImportNotice.MergeAppended(outcome.appendedChapters)
                else ImportNotice.MergeEquivalent
            ImportMergeResult.Diverged -> ImportNotice.MergeDiverged
            ImportMergeResult.TargetNotLocal -> ImportNotice.MergeTargetNotLocal
            ImportMergeResult.EntryMissing -> ImportNotice.MergeEntryMissing
            ImportMergeResult.Protected -> ImportNotice.MergeProtected
        }
    }

    /** 仅覆盖用户确认过的版本。重复导入同一原件时，自己不参与删除。 */
    private suspend fun applyOverwrite(
        replacement: ImportReplacement,
        matches: List<ImportMatch>,
    ) {
        for (match in matches) {
            if (match.noteUrl == replacement.book.noteUrl) continue
            val old = bookShelfRepository.getBookByUrl(match.noteUrl) ?: continue
            if (old.entryId == match.entryId) bookShelfRepository.removeFromShelf(old, replacement)
        }
    }

    fun resolve(expected: ImportDuplicateState.Detected, resolution: DuplicateResolution) {
        val request = pending ?: return
        if (request.prompt === expected) request.answer.complete(resolution)
    }

    private companion object {
        const val TAG = "LocalImportCoordinator"
    }
}
