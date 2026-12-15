package com.ebook.book.download

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 下载管理页的按书聚合模型。
 *
 * - [remaining]：队列里这本书还没下完的章数（随任务增删变化）
 * - [totalChapters]/[cachedChapters]：全书章节数与已缓存数，构成"全书缓存覆盖率"进度条
 * - [tag]：该书书源归属标记（二级视图取 parser 与缓存定位用，来自组内首条任务）
 * - [activeChapter]：当前正在下载的章节（仅活跃书有值）
 *
 * 两个进度口径刻意分开：队列剩余反映"这批任务还剩多少"，覆盖率反映"全书已可离线的比例"，
 * 前者随批次消长、后者随阅读/下载单调增长，混在一起会误导用户（见 DownloadRepository.getCacheCoverage）。
 * 下载进度（[activeChapter] / 队列剩余）≠ 全书覆盖率（[cachedChapters]/[totalChapters]）。
 */
data class DownloadBookGroup(
    val noteUrl: String,
    val bookName: String,
    val coverUrl: String,
    val tag: String,
    val remaining: Int,
    val totalChapters: Int,
    val cachedChapters: Int,
    /** 当前正在下载的章节（仅活跃书有值；下载进度口径之一，见类 KDoc；仅服务 Progress 时展示，暂停/完成不显示） */
    val activeChapter: DownloadChapterEntity? = null,
    /** 该书是否处于按书暂停（任务保留、取篇跳过，见 ADR-0036）：一级书行据此显示「已暂停」胶囊 */
    val paused: Boolean = false,
)

/** 下载中心页面级步骤：一级按书列表 / 二级某书选章（整屏切换）。 */
sealed interface DownloadCenterStep {
    data object Books : DownloadCenterStep

    /** [focusChapter]：阅读器进入时携带的当前章（>=0 才启用预勾选与定位；一级入口为 -1）。 */
    data class PickBook(val noteUrl: String, val tag: String, val focusChapter: Int) : DownloadCenterStep
}

/**
 * 二级选章页的装载结果，三态分开（加载中 / 书不在架 / 就绪）。
 *
 * 刻意不把 [Absent] 与 [Loading] 合并成同一个 null：两者都会渲染成页面的替代视图，
 * 混在一起会把「该书不在书架」的独立空态说成「正在加载…」，误导用户一直等。
 * 装载过程中的数据库/章文件 IO 异常落 [Failed]，避免卡在加载态或把失败伪装成空。
 */
sealed interface BookSelectionState {
    /** 首次进入 / 换书时的装载中。 */
    data object Loading : BookSelectionState

    /** 书架查无此书（阅读器入口先确保在架不会到这；一级入口的书被移出书架但队列任务残留时会到这）。 */
    data object Absent : BookSelectionState

    /** 装载失败（Room / 章文件 IO 异常）。 */
    data object Failed : BookSelectionState

    /** 装载完成，页面渲染选中数据。 */
    data class Ready(val selection: BookChapterSelection) : BookSelectionState
}

/**
 * 二级视图数据：书信息 + 章目录 + 缓存/队列事实 + 当前下载章 + 预勾选 + 焦点章。
 *
 * [initialSelected] 只在「从阅读器进入（带了焦点章）」时非空：沿用原下载面板
 * 的「当前章 + 50 章内未缓存且未排队者」一键下载预勾选；从一级进入则为空集。
 * [focusChapter] 与预勾选解耦：它是阅读器当前章本身（>=0），预勾选可能因范围全缓存
 * 而为空，但它仍用于「默认展开含当前章的那一组」（ADR-0034），不能从预勾选反推。
 */
data class BookChapterSelection(
    val noteUrl: String,
    val tag: String,
    val bookName: String,
    val coverUrl: String,
    val chapters: List<ChapterListEntity>,
    val cachedIndices: Set<Int>,
    val queuedIndices: Set<Int>,
    val activeChapterIndex: Int?,
    val initialSelected: Set<Int>,
    /** 阅读器进入时携带的当前章（>=0 有效；一级入口为 -1）。 */
    val focusChapter: Int = -1,
    /** 该书是否处于按书暂停（见 ADR-0036）：二级据此显示「已暂停」胶囊并把主操作切到「继续下载」。 */
    val paused: Boolean = false,
)

/**
 * 下载中心的一次性**语义结论**：只带语义与异常，句子归页面（ADR-0061）。
 *
 * 装载失败这一档仍走共享的 `reportFailure` 上报（「A0230 会话过期已由网络层全局处置、
 * 这里只记日志不重复提示」那条不变量由它收口），只是**文案改由页面拼**。
 *
 * 「启动被系统挡下」不是失败（没有异常、也没有会话过期语义），但它同样只发结论：
 * 这条提示的展示方式与位置归页面。本 VM 虽然还被 `BookShelfPage` 以 `hiltViewModel()` 承载，
 * 但书架宿主只读 `remainingCount`，从不触发下载动作；`sendAction` 的两个调用点
 * （`resumeIfPending` / `resumeBook`）都只在下载中心页的编排路径上。结论经 `UiEffect` 通道
 * 下发（页面未消费时在通道内缓冲），页面重建后仍能收到，不存在「该提示的没提示」。
 */
sealed interface DownloadCenterNotice {

    /** 服务启动被系统拒绝（dataSync 前台配额用尽）：任务仍在库里，稍后重试即续跑 */
    data object StartRestricted : DownloadCenterNotice

    /** 二级选章数据装载失败（Room / 章文件 IO 异常）；[cause] 交回 `reportFailure` 的共享口径 */
    data class LoadFailed(val cause: Throwable) : DownloadCenterNotice
}

/**
 * 下载管理页 ViewModel（依赖 [DownloadRepository] 供数；MVI 下不再有 Model 泛型位）。
 *
 * 职责：
 * 1. 把 `download_chapter` 队列表按书分组，并叠加全书缓存覆盖率（页面数据源）
 * 2. 承接服务状态流 [downloadState]，标记"当前正在下载的章节"（高亮）
 * 3. 发送开始/暂停/取消动作（与通知按钮同一 Intent 直达 [DownloadService]，
 *    不依赖页面存活的回调）
 * 4. 暴露 [remainingCount]（队列剩余数）供书架下载图标角标订阅
 *
 * 注：本页与书架页各自持有独立实例（ViewModel 按宿主作用域隔离），数据经 Model 实时查库，
 * 因此不存在"晚开页面拿到旧快照"的问题——[downloadState] 的 replay=1 仅用于兜底当前进度。
 */
/** 下载管理页 MVI 状态。 */
data class DownloadManageState(
    val groups: List<DownloadBookGroup> = emptyList(),
    val step: DownloadCenterStep = DownloadCenterStep.Books,
    val bookSheet: BookSelectionState? = null,
    val remainingCount: Int = 0,
) : UiState

/** 下载管理页用户意图。 */
sealed interface DownloadManageIntent : UiIntent {
    data class OpenBook(val noteUrl: String, val tag: String, val focusChapter: Int = -1) : DownloadManageIntent
    data object BackToBooks : DownloadManageIntent
    data object RefreshSelection : DownloadManageIntent
    data class ConfirmDownload(val selected: Set<Int>) : DownloadManageIntent
    data class PauseBook(val noteUrl: String) : DownloadManageIntent
    data class ResumeBook(val noteUrl: String) : DownloadManageIntent
    data class CancelBook(val noteUrl: String) : DownloadManageIntent
}

/** 下载管理页一次性副作用。 */
sealed interface DownloadManageEffect : UiEffect {
    data class ShowNotice(val notice: DownloadCenterNotice) : DownloadManageEffect
}

@HiltViewModel
class DownloadManageViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadRepository: DownloadRepository,
) : MviViewModel<DownloadManageState, DownloadManageIntent, DownloadManageEffect>(DownloadManageState()) {

    private var pendingFocusChapter: Int = -1
    private var loadJob: Job? = null
    private val session = DownloadCenterSession()

    init {
        viewModelScope.launch {
            downloadRepository.observeRemainingCount().collect { count ->
                setState { copy(remainingCount = count) }
            }
        }
    }

    override fun onFirstLoad() {
        loadGroups()
        resumeIfPending()
        viewModelScope.launch {
            downloadRepository.downloadState.collect(::onDownloadState)
        }
    }

    override fun handleIntent(intent: DownloadManageIntent) {
        when (intent) {
            is DownloadManageIntent.OpenBook -> openBook(intent.noteUrl, intent.tag, intent.focusChapter)
            DownloadManageIntent.BackToBooks -> backToBooks()
            DownloadManageIntent.RefreshSelection -> refreshSelection()
            is DownloadManageIntent.ConfirmDownload -> confirmDownload(intent.selected)
            is DownloadManageIntent.PauseBook -> pauseBook(intent.noteUrl)
            is DownloadManageIntent.ResumeBook -> resumeBook(intent.noteUrl)
            is DownloadManageIntent.CancelBook -> cancelBook(intent.noteUrl)
        }
    }

    private fun loadGroups() {
        viewModelScope.launch {
            val pausedBooks = downloadRepository.getPausedBooks()
            val grouped = downloadRepository.getAllTasks()
                .groupBy { it.noteUrl }
                .map { (noteUrl, tasks) ->
                    val first = tasks.first()
                    val coverage = downloadRepository.getCacheCoverage(noteUrl, first.tag)
                    DownloadBookGroup(
                        noteUrl = noteUrl,
                        bookName = first.bookName,
                        coverUrl = first.coverUrl,
                        tag = first.tag,
                        remaining = tasks.size,
                        totalChapters = coverage.total,
                        cachedChapters = coverage.cached,
                        activeChapter = session.activeChapter(tasks),
                        paused = noteUrl in pausedBooks
                    )
                }
            setState { copy(groups = grouped) }
        }
    }

    private fun onDownloadState(state: DownloadState) {
        val targets = session.onDownloadState(state)
        if (DownloadRefreshTarget.Groups in targets) loadGroups()
        if (DownloadRefreshTarget.Selection in targets) refreshSelection()
    }

    private fun sendAction(action: String) {
        if (!DownloadService.start(context, DownloadService.buildActionIntent(context, action))) {
            sendEffect(DownloadManageEffect.ShowNotice(DownloadCenterNotice.StartRestricted))
        }
    }

    /**
     * 打开页面时：若队列还有任务，恢复下载（对齐原弹窗 initWait 的自动续跑）。
     *
     * 必须先确认有任务再发 RESUME——空队列发 RESUME 会走到 finishDownload，
     * 误发"下载完成"通知与 Toast（见 DownloadService.toDownload 的无任务分支）。
     */
    private fun resumeIfPending() {
        viewModelScope.launch {
            if (downloadRepository.findLatestDownloadTask() != null) {
                sendAction(DownloadService.ACTION_RESUME)
            }
        }
    }

    private fun cancelBook(noteUrl: String) {
        viewModelScope.launch {
            downloadRepository.deleteTasksForBook(noteUrl)
            loadGroups()
        }
    }

    private fun pauseBook(noteUrl: String) {
        viewModelScope.launch {
            downloadRepository.pauseBook(noteUrl)
            loadGroups()
            refreshSelection()
        }
    }

    private fun resumeBook(noteUrl: String) {
        viewModelScope.launch {
            downloadRepository.resumeBook(noteUrl)
            sendAction(DownloadService.ACTION_RESUME)
            loadGroups()
            refreshSelection()
        }
    }

    private fun openBook(noteUrl: String, tag: String, focusChapter: Int = -1) {
        loadJob?.cancel()
        pendingFocusChapter = focusChapter
        setState {
            copy(
                step = DownloadCenterStep.PickBook(noteUrl, tag, focusChapter),
                bookSheet = BookSelectionState.Loading,
            )
        }
        loadSelection()
    }

    private fun refreshSelection() {
        if (currentState.step is DownloadCenterStep.PickBook) {
            loadJob?.cancel()
            loadSelection()
        }
    }

    private fun loadSelection() {
        val pick = currentState.step as? DownloadCenterStep.PickBook ?: return
        val noteUrl = pick.noteUrl
        val tag = pick.tag
        loadJob = viewModelScope.launch {
            try {
                val full = downloadRepository.getBookFullInfo(noteUrl)
                if (full == null) {
                    setState { copy(bookSheet = BookSelectionState.Absent) }
                    return@launch
                }
                val pausedBooks = downloadRepository.getPausedBooks()
                val chapters = full.chapters
                val cached = downloadRepository.getCachedIndices(noteUrl, tag, chapters)
                val tasks = downloadRepository.getTasksByBook(noteUrl)
                val queued = tasks.mapTo(mutableSetOf()) { it.durChapterIndex }
                val active = session.activeChapter(tasks)?.durChapterIndex
                val initialSelected = initialChapterSelection(
                    chapters = chapters,
                    cachedIndices = cached,
                    queuedIndices = queued,
                    focusChapter = pendingFocusChapter,
                )
                setState {
                    copy(
                        bookSheet = BookSelectionState.Ready(
                            BookChapterSelection(
                                noteUrl = noteUrl,
                                tag = tag,
                                bookName = full.info?.name ?: "",
                                coverUrl = full.info?.coverUrl ?: "",
                                chapters = chapters,
                                cachedIndices = cached,
                                queuedIndices = queued,
                                activeChapterIndex = active,
                                initialSelected = initialSelected,
                                focusChapter = pendingFocusChapter,
                                paused = noteUrl in pausedBooks,
                            )
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "loadSelection 失败", e)
                setState { copy(bookSheet = BookSelectionState.Failed) }
                sendEffect(DownloadManageEffect.ShowNotice(DownloadCenterNotice.LoadFailed(e)))
            }
        }
    }

    private fun backToBooks() {
        loadJob?.cancel()
        setState { copy(step = DownloadCenterStep.Books, bookSheet = null) }
    }

    private fun confirmDownload(selected: Set<Int>) {
        val ready = currentState.bookSheet as? BookSelectionState.Ready ?: return
        val selection = ready.selection
        val plan = planChapterDownload(selection, selected)
        if (plan.tasks.isEmpty()) return
        setState {
            copy(
                bookSheet = BookSelectionState.Ready(
                    session.optimisticEnqueue(
                        selection,
                        queuedIndices = plan.tasks.map { it.durChapterIndex }.toSet(),
                    )
                )
            )
        }
        viewModelScope.launch {
            downloadRepository.resumeBook(selection.noteUrl)
            downloadRepository.startDownload(plan.tasks)
        }
    }
}
