package com.ebook.book.reader

import androidx.lifecycle.viewModelScope
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.ContentReader
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.event.DBCode
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 阅读页 MVI 状态：会话对外只暴露这一份不可变快照。
 *
 * [shelf] 只是打开时的快照；[chapterIndex]/[pageIndex] 才是实时位置。
 * `shelf.durChapter`/`durChapterPage` 是持久化字段，不参与实时定位，只在保存进度时合并：
 * `BookShelfEntity.copy()` 是浅拷贝、不复制目录，但每翻一页都合并仍要多分配一份实体与状态。
 */
data class BookReadState(
    val shelf: BookShelfEntity? = null,
    val chapterIndex: Int = 0,
    val pageIndex: Int = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN,
    val inShelf: Boolean = false,
    /** 书架归属查询是否已落定；宿主据此放行首屏，不再另设事件。 */
    val shelfChecked: Boolean = false,
) : UiState {
    val chapterCount: Int get() = shelf?.chapterList?.size ?: 0
    val chapterTitle: String? get() = shelf?.chapterList?.getOrNull(chapterIndex)?.durChapterName

    /** 滑条位置以章数封顶：越界的实时章不应把滑条拖出轨道。 */
    val sliderValue: Float
        get() = (chapterIndex + 1).coerceIn(1, chapterCount.coerceAtLeast(1)).toFloat()
}

/** 阅读页用户意图。 */
sealed interface BookReadIntent : UiIntent {
    data class AdoptBook(val shelf: BookShelfEntity) : BookReadIntent
    data class OpenFromStore(val noteUrl: String) : BookReadIntent
    data class AdoptAfterSourceSwitch(val shelf: BookShelfEntity) : BookReadIntent
    data class UpdateProgress(val chapterIndex: Int, val pageIndex: Int) : BookReadIntent
    data class PageDisplayed(val visible: ReaderPageUi.Loaded) : BookReadIntent
    data class SaveProgress(val visible: ReaderPageUi.Loaded?) : BookReadIntent
    data object CheckInShelf : BookReadIntent
    data class AddToShelf(val onSuccess: () -> Unit = {}) : BookReadIntent
    data object RefreshCurrentChapter : BookReadIntent
}

/** 阅读页一次性副作用：需要导航/关页的异步结果由宿主统一消费。 */
sealed interface BookReadEffect : UiEffect {
    data class OpenFromStoreFailed(val noteUrl: String) : BookReadEffect
    data class PageRefreshed(val chapterIndex: Int, val pageIndex: Int) : BookReadEffect
}

/**
 * 阅读页 ViewModel：持有唯一的 [session] 并对 MVI 界面发布 [BookReadState]。
 *
 * 页面只读 `uiState`、只发 [BookReadIntent]；会话的内部写入完成后同步 `uiState`，
 * 不让 Compose 再走一条旁路状态流。`session` 仅保留 `internal` 供同模块测试直接锁会话语义。
 */
@HiltViewModel
class BookReadViewModel @Inject constructor(
    bookShelfRepository: ShelfRepository,
    contentReader: ContentReader,
    chapterTocSync: ChapterTocSync,
) : MviViewModel<BookReadState, BookReadIntent, BookReadEffect>(BookReadState()) {

    /** 阅读位置的单一所有者；页面不直接访问，测试仍可经它锁会话协议。 */
    internal val session = ReaderSession(
        RepositoryReaderSessionGateway(bookShelfRepository, contentReader, chapterTocSync),
    )

    override fun handleIntent(intent: BookReadIntent) {
        when (intent) {
            is BookReadIntent.AdoptBook -> {
                session.adopt(intent.shelf)
                publishSessionState()
            }
            is BookReadIntent.OpenFromStore -> openFromStore(intent.noteUrl)
            is BookReadIntent.AdoptAfterSourceSwitch -> {
                session.adoptAfterSourceSwitch(intent.shelf)
                publishSessionState()
            }
            is BookReadIntent.UpdateProgress -> {
                session.updateProgress(intent.chapterIndex, intent.pageIndex)
                publishSessionState()
            }
            is BookReadIntent.PageDisplayed -> session.pageDisplayed(intent.visible)
            is BookReadIntent.SaveProgress -> viewModelScope.launch { session.saveProgress(intent.visible) }
            BookReadIntent.CheckInShelf -> viewModelScope.launch {
                session.checkInShelf()
                publishSessionState()
            }
            is BookReadIntent.AddToShelf -> viewModelScope.launch {
                val added = session.addToShelf()
                publishSessionState()
                if (added) intent.onSuccess()
            }
            BookReadIntent.RefreshCurrentChapter -> viewModelScope.launch {
                session.refreshCurrentChapter()?.let { (chapterIndex, pageIndex) ->
                    sendEffect(BookReadEffect.PageRefreshed(chapterIndex, pageIndex))
                }
            }
        }
    }

    private fun openFromStore(noteUrl: String) {
        viewModelScope.launch {
            if (!session.openFromStore(noteUrl)) {
                sendEffect(BookReadEffect.OpenFromStoreFailed(noteUrl))
            }
            publishSessionState()
        }
    }

    /** 把会话的最新快照投影进 MVI 状态；会话写入在主线程完成，调用后可立即读到新值。 */
    private fun publishSessionState() {
        val next = session.state.value
        setState { next }
    }

    /** 正文读取是只读数据动作，不改变页面状态；页面经它取章不接触会话对象。 */
    internal suspend fun loadChapter(index: Int): ReaderChapterText? = session.loadChapter(index)

    /** 取某章目录项（只读），供控件显示标题与导航区使用。 */
    internal fun chapterAt(index: Int): ChapterListEntity? = session.chapterAt(index)

    /**
     * 追更是后台自动动作，结局由页面决定怎么提示；状态仍由 ViewModel 同步进 [BookReadState]。
     */
    internal suspend fun appendIfAtTail(): ReaderAppendResult {
        val result = session.appendIfAtTail()
        publishSessionState()
        return result
    }

    companion object {
        const val OPEN_FROM_OTHER: Int = 0
        const val OPEN_FROM_APP: Int = 1
        const val TAG: String = "BookReadViewModel"
    }
}
