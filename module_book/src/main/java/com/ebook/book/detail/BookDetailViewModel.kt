package com.ebook.book.detail

import com.xrn1997.common.util.Logger
import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.analyze.source.parserOrThrow
import com.ebook.common.repository.BookShelfEvent
import com.ebook.common.repository.ChapterSyncResult
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Collections
import javax.inject.Inject

/** 详情页用户意图。 */
sealed interface BookDetailIntent : UiIntent {
    data class InitFromBookShelf(val shelf: BookShelfEntity) : BookDetailIntent
    data class InitFromSearch(val searchBook: SearchBookEntity) : BookDetailIntent
    data object RetryLoad : BookDetailIntent
    data object AddToBookShelf : BookDetailIntent
    data object RemoveFromBookShelf : BookDetailIntent
}

/** 详情页一次性副作用。 */
sealed interface BookDetailEffect : UiEffect {
    data class ShowNotice(val notice: BookDetailNotice) : BookDetailEffect
    data object Finish : BookDetailEffect
}

/**
 * 详情页的一次性**语义结论**：只带语义与数字，句子归 [BookDetailActivity]（ADR-0061）。
 *
 * 本页的提示分两类出口，都在页面里按分支分流（映射表不带 `else`，新增一档编译不过）：
 * - [SourceInvalid] 是**失败**，页面仍走共享的 `reportFailure(TAG, cause)`——
 *   「A0230 会话过期已由网络层全局处置、这里只记日志不重复提示」那条不变量由它收口；
 * - 其余三档是「做完了什么」的回显/固定失败文案，页面直接提示，与改动前同一条 Toast 路径。
 *
 * 结论经 [BookDetailEffect.ShowNotice] 发送，在测试里可直接用 `uiEffect` 断言。
 */
sealed interface BookDetailNotice {

    /** 目录重抓追加了新章：[count] 是本次追加的章数（`chapters_appended` 的带参占位） */
    data class ChaptersAppended(val count: Int) : BookDetailNotice

    /** 加入书架写库失败 */
    data object AddShelfFailed : BookDetailNotice

    /** 移出书架写库失败 */
    data object RemoveShelfFailed : BookDetailNotice

    /**
     * 这本书绑定的源已不在清单里（或那一行规则读不出）。
     *
     * 带 [cause] 而不是只发一句话：页面要拿它去 `reportFailure`，判会话过期那条不变量
     * 只在异常还在时才有意义。它的 message 形如「书源已失效：<URL>」，直接把 message
     * 上屏等于把内部标识甩给用户，所以页面取的是资源文案。
     */
    data class SourceInvalid(val cause: Throwable) : BookDetailNotice
}

/**
 * 详情页 UI 状态（可观察，驱动 Compose 重组）。
 *
 * 历史背景：原实现中 mBookShelf/inBookShelf 为普通字段，经 updateViewEvent/
 * bookShelfErrorEvent 通知 Activity 手动刷新；Compose 化后两个事件流无订阅者，
 * 普通字段又不会触发重组，导致网络拉取完成后页面永不刷新（书架状态、章节数据、
 * 失败态全部静默丢失）——故收敛为单一 StateFlow。
 *
 * @property bookShelf 详情实体（含章节列表）；书架入口直接本地填充，搜索入口经网络拉取后回填
 * @property inBookShelf 当前书是否已在书架（书架事件实时修正）
 * @property loading 详情网络拉取中（仅搜索入口）
 * @property loadError 详情网络拉取失败（可点击重试）
 * @property tocDiverged 目录重抓判定为分叉（本地不是远端的前缀），本地目录未作改动，需用户处置
 */
data class BookDetailUiState(
    val bookShelf: BookShelfEntity? = null,
    val inBookShelf: Boolean = false,
    val loading: Boolean = false,
    val loadError: Boolean = false,
    /**
     * 只在本次会话内成立、不持久化：限频挡掉了窗口内的重复检查，所以用户下一次进来
     * 看不到这条提示是可接受的（第一次已经看到了），且到期后会重新检查并重新提示 ——
     * 分叉是持续性故障，重复提示是对的。要做成常驻标记需要落库，属阶段 2。
     */
    val tocDiverged: Boolean = false,
) : UiState

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val bookShelfRepository: ShelfRepository,
    private val sourceResolver: SourceResolver,
    private val chapterTocSync: ChapterTocSync,
) : MviViewModel<BookDetailUiState, BookDetailIntent, BookDetailEffect>(BookDetailUiState()) {
    val bookShelfList: MutableList<BookShelfEntity> =
        Collections.synchronizedList(ArrayList())
    var searchBook: SearchBookEntity? = null

    private var initialized: Boolean = false

    /** 当前详情实体快照：供 Activity 跳转阅读器/增删书架使用 */
    val mBookShelf: BookShelfEntity? get() = currentState.bookShelf

    /** 当前书是否已在书架 */
    val inBookShelf: Boolean get() = currentState.inBookShelf

    init {
        // 书架事件同步：收进 VM（viewModelScope），旋转重建不重复收集、不重复累积。
        viewModelScope.launch {
            bookShelfRepository.bookShelfEvents.collect { event ->
                when (event) {
                    is BookShelfEvent.Added -> {
                        synchronized(bookShelfList) { bookShelfList.add(event.bookShelf) }
                        if (mBookShelf?.noteUrl == event.bookShelf.noteUrl ||
                            searchBook?.noteUrl == event.bookShelf.noteUrl
                        ) {
                            setState { copy(inBookShelf = true) }
                            searchBook?.let { it.add = true }
                        }
                    }
                    // 书架中移除书籍时关闭详情页（保持原 Activity 侧行为：任一移除事件即关闭）
                    is BookShelfEvent.Removed -> sendEffect(BookDetailEffect.Finish)
                    // 阅读进度与详情页无关
                    is BookShelfEvent.ProgressUpdated -> Unit
                    // 匹配校准与目录重抓由详情页发起，页面已同步状态。
                    is BookShelfEvent.MatchMetaUpdated, is BookShelfEvent.ChaptersUpdated -> Unit
                }
            }
        }
    }

    override fun handleIntent(intent: BookDetailIntent) {
        when (intent) {
            is BookDetailIntent.InitFromBookShelf -> {
                if (initialized) return
                initialized = true
                initFromBookShelf(intent.shelf)
            }
            is BookDetailIntent.InitFromSearch -> {
                if (initialized) return
                initialized = true
                initFromSearch(intent.searchBook)
                getBookShelfInfo()
            }
            BookDetailIntent.RetryLoad -> getBookShelfInfo()
            BookDetailIntent.AddToBookShelf -> addToBookShelf()
            BookDetailIntent.RemoveFromBookShelf -> removeFromBookShelf()
        }
    }

    /**
     * 书架入口：先用本地实体立即渲染（页面不空白），随后静默重抓一次目录。
     */
    private fun initFromBookShelf(shelf: BookShelfEntity) {
        setState { copy(bookShelf = shelf, inBookShelf = true) }
        syncChaptersQuietly(shelf)
    }

    /**
     * 静默目录重抓：只有追加成功时报一句条数、只有判定分叉时留一条常驻提示，
     * 其余结局（`Throttled` / `UpToDate` / `NotNetworkBook` / `Failed`）都不出声。
     */
    private fun syncChaptersQuietly(shelf: BookShelfEntity) {
        viewModelScope.launch {
            when (val result = chapterTocSync.syncChaptersFromSource(shelf)) {
                is ChapterSyncResult.Appended -> {
                    val stored = chapterTocSync.getStoredChapters(shelf.noteUrl)
                    setState {
                        val current = bookShelf ?: return@setState this
                        copy(bookShelf = current.copy(chapterList = stored))
                    }
                    sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.ChaptersAppended(result.appended.size)))
                }

                is ChapterSyncResult.Diverged ->
                    setState { copy(tocDiverged = true) }

                is ChapterSyncResult.Failed -> Logger.e(
                    TAG,
                    "目录静默重抓失败，本地目录未受影响因而不打扰用户：${shelf.noteUrl}",
                    result.cause,
                )

                ChapterSyncResult.UpToDate,
                ChapterSyncResult.Throttled,
                ChapterSyncResult.NotNetworkBook -> Unit
            }
        }
    }

    /** 搜索入口：先用传入实体展示基本信息，书架状态取列表页标记，详情待网络拉取 */
    private fun initFromSearch(searchBook: SearchBookEntity) {
        this.searchBook = searchBook
        setState { copy(inBookShelf = searchBook.add, loading = true) }
    }

    /**
     * 拉取书籍详情与章节列表（仅搜索入口调用）。
     *
     * 失败语义：只置 [BookDetailUiState.loadError]，不清空已有 [BookDetailUiState.bookShelf]。
     */
    private fun getBookShelfInfo() {
        viewModelScope.launch {
            setState { copy(loading = true, loadError = false) }
            try {
                val bookShelves = bookShelfRepository.getAllBooks()
                synchronized(bookShelfList) {
                    bookShelfList.clear()
                    bookShelfList.addAll(bookShelves)
                }

                val searchBook = searchBook
                if (searchBook == null) {
                    setState { copy(loading = false, loadError = true) }
                    return@launch
                }
                val bookShelf = fetchBookInfo(searchBook) ?: run {
                    setState { copy(loading = false, loadError = true) }
                    return@launch
                }

                val shelfRow = bookShelfList.find { it.noteUrl == bookShelf.noteUrl }
                shelfRow?.let {
                    // 进度取书架那条记录的：用户读到哪儿是库内的事实
                    bookShelf.durChapter = it.durChapter
                    bookShelf.durChapterPage = it.durChapterPage
                }

                val bookShelfWebChapter = fetchChapterList(bookShelf)
                if (bookShelfWebChapter == null) {
                    setState { copy(loading = false, loadError = true) }
                    return@launch
                }
                val displayShelf = if (shelfRow != null) {
                    if (shelfRow.tag == bookShelf.tag) {
                        when (val result = chapterTocSync.appendRemoteChapters(
                            bookShelf,
                            bookShelfWebChapter.chapterList,
                        )) {
                            is ChapterSyncResult.Appended ->
                                sendEffect(
                                    BookDetailEffect.ShowNotice(
                                        BookDetailNotice.ChaptersAppended(result.appended.size)
                                    )
                                )

                            is ChapterSyncResult.Diverged ->
                                setState { copy(tocDiverged = true) }

                            is ChapterSyncResult.Failed -> Logger.e(
                                TAG,
                                "搜索入口的目录落库未完成，页面改用库里那份：${bookShelf.noteUrl}",
                                result.cause,
                            )

                            ChapterSyncResult.UpToDate,
                            ChapterSyncResult.Throttled,
                            ChapterSyncResult.NotNetworkBook -> Unit
                        }
                    }
                    bookShelfWebChapter.copy(
                        chapterList = chapterTocSync.getStoredChapters(bookShelf.noteUrl),
                    )
                } else {
                    bookShelfWebChapter
                }
                setState {
                    copy(bookShelf = displayShelf, inBookShelf = shelfRow != null, loading = false)
                }
            } catch (e: Exception) {
                Logger.e(TAG, "subscribe onError: ", e)
                setState { copy(loading = false, loadError = true) }
            }
        }
    }

    private fun addToBookShelf() {
        mBookShelf?.let { shelf ->
            viewModelScope.launch {
                try {
                    bookShelfRepository.addToShelf(shelf)
                    Logger.d(TAG, "addToBookShelf: ${shelf.noteUrl}")
                } catch (e: Exception) {
                    Logger.e(TAG, "addToBookShelf failed: ${shelf.noteUrl}", e)
                    sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.AddShelfFailed))
                }
            }
        }
    }

    private fun removeFromBookShelf() {
        mBookShelf?.let { shelf ->
            viewModelScope.launch {
                try {
                    bookShelfRepository.removeFromShelf(shelf)
                } catch (e: Exception) {
                    Logger.e(TAG, "removeFromBookShelf failed: ${shelf.noteUrl}", e)
                    sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.RemoveShelfFailed))
                }
            }
        }
    }

    /**
     * 从 SearchBookEntity 构造 BookShelfEntity 并拉详情（原 BookDetailModel.fetchBookInfo 逻辑）。
     */
    private suspend fun fetchBookInfo(searchBook: SearchBookEntity): BookShelfEntity? {
        return try {
            val shelf = BookShelfEntity(
                noteUrl = searchBook.noteUrl,
                finalDate = System.currentTimeMillis(),
                durChapter = 0,
                durChapterPage = 0,
                tag = searchBook.tag
            )
            val parser = sourceResolver.parserOrThrow(searchBook.tag)
            parser.getBookInfo(shelf)
        } catch (e: CancellationException) {
            // 取消不是「拉不到详情」：吞掉会让销毁中的页面渲染成错误态
            throw e
        } catch (e: BookSourceNotFoundException) {
            sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.SourceInvalid(e)))
            Logger.e(TAG, "fetchBookInfo 书源已失效: ${searchBook.tag} / ${searchBook.noteUrl}", e)
            null
        } catch (e: Exception) {
            Logger.e(TAG, "fetchBookInfo failed: ${searchBook.noteUrl}", e)
            null
        }
    }

    /**
     * 获取章节列表（原 BookDetailModel.fetchChapterList 逻辑）
     */
    private suspend fun fetchChapterList(bookShelf: BookShelfEntity): BookShelfEntity? {
        return try {
            val parser = sourceResolver.parserOrThrow(bookShelf.tag)
            // getChapterList 返回非空包装对象（data 才可能为空），不需要安全调用
            parser.getChapterList(bookShelf).data
        } catch (e: CancellationException) {
            // 取消不是"取不到章节"：吞掉会让调用方把销毁中的页面渲染成空目录
            throw e
        } catch (e: BookSourceNotFoundException) {
            sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.SourceInvalid(e)))
            Logger.e(TAG, "fetchChapterList 书源已失效: ${bookShelf.tag} / ${bookShelf.noteUrl}", e)
            null
        } catch (e: Exception) {
            Logger.e(TAG, "fetchChapterList failed: ${bookShelf.noteUrl}", e)
            null
        }
    }
}
