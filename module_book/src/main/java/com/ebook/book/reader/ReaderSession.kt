package com.ebook.book.reader

import com.ebook.common.analyze.local.ChapterContent
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** 一章的正文及其定位信息；宿主用 [contentRef] 做分页缓存键。 */
internal data class ReaderChapterText(
    val title: String,
    val contentRef: String,
    val text: String,
)

/** [Appended] 表示当前读者可见的新增章节。 */
internal sealed class ReaderAppendResult {
    /** 不在末章，未发任何网络请求 */
    data object NotAtTail : ReaderAppendResult()

    /** 静默跳过，不提示用户 */
    data object Skipped : ReaderAppendResult()

    /** 追加成功；[count] 是本次新增的章数 */
    data class Appended(val count: Int) : ReaderAppendResult()
}

/**
 * [ReaderSession] 的数据出口，由仓库适配器实现；测试用假件替换。
 *
 * 数据动作（正文读取、追更同步、落库与书架查询）都是 suspend：要进 IO，会话自身不持线程。
 * [markReading] 例外地是同步的：它只写一条本地标记（SharedPreferences），
 * 与这些 IO 动作没有先后依赖，也没有让会话为它变成 suspend 的理由。
 */
internal interface ReaderSessionGateway {
    suspend fun findEntryUrl(entryId: String): String?
    suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity?
    suspend fun getBookByUrl(noteUrl: String): BookShelfEntity?
    suspend fun saveProgress(shelf: BookShelfEntity)
    suspend fun loadChapter(shelf: BookShelfEntity, chapter: ChapterListEntity): ChapterContent?
    suspend fun refreshChapter(shelf: BookShelfEntity, index: Int, contentRef: String = "")
    suspend fun syncAndReadGrowth(shelf: BookShelfEntity): BookShelfEntity?
    suspend fun switchSource(shelf: BookShelfEntity, target: SearchBookEntity): Result<BookShelfEntity>
    suspend fun addToShelf(shelf: BookShelfEntity): BookShelfEntity

    /** 打开成功后记录阅读会话，供意外退出后恢复。 */
    fun markReading(noteUrl: String, entryId: String)
    fun clearReading(noteUrl: String?, entryId: String)
}

/**
 * 阅读位置的单一所有者：持有书架快照、当前 `(章, 页)`，并派生标题/章数/滑条值。
 *
 * 宿主只经 [state] 读，位置经 [adopt]/[openFromStore]/[adoptAfterSourceSwitch]/[updateProgress] 写，
 * 不再各自维护位置副本；进度仍由宿主在 `onPause` 调 [saveProgress] 落库。
 */
internal class ReaderSession(private val gateway: ReaderSessionGateway) {

    private val mutableState = MutableStateFlow(BookReadState())
    val state: StateFlow<BookReadState> = mutableState.asStateFlow()

    private var syncInFlight = false
    private var pendingAnchor: ReaderTextAnchor? = null

    /** 只保留定位数据。翻向尚未装好的页面时，不能让占位页覆盖本次会话的进度。 */
    private data class Displayed(
        val chapter: Int,
        val page: Int,
        val ref: String,
        val anchor: ReaderTextAnchor?,
    )

    private var lastDisplayed: Displayed? = null

    fun adopt(shelf: BookShelfEntity) = accept(shelf, stored = false)

    suspend fun openFromStore(
        noteUrl: String?,
        entryId: String,
        position: ReaderPosition? = null,
        fromShelf: Boolean = false,
    ): Boolean {
        val url = noteUrl ?: gateway.findEntryUrl(entryId) ?: return false
        val book = gateway.getBookWithDetails(url) ?: return false
        currentCoroutineContext().ensureActive()
        if (entryId != book.entryId) return false
        return restore(book, position, fromShelf)
    }

    fun restore(book: BookShelfEntity, position: ReaderPosition? = null, fromShelf: Boolean = false): Boolean {
        if (book.entryId.isBlank()) return false
        val chapters = book.chapterList
        if (chapters.isEmpty()) {
            // 旧网络书允许手动换源，但不能让冷启动自动发起搜索。
            if (!fromShelf || position != null || book.tag == BookShelfEntity.LOCAL_TAG) return false
            mutableState.value = BookReadState(
                shelf = book, chapterIndex = book.durChapter.coerceAtLeast(0), inShelf = true,
            )
            return true
        }

        // 优先恢复本次会话。旧库可能已丢章，持久位置不能直接当作当前下标。
        fun index(ref: String) = chapters.indexOfFirst { it.contentRef == ref }.takeIf { it >= 0 }
        // 跨端确认的章节若已被移除，不能悄悄套用另一章的进度。
        val saved = position?.let { index(it.ref) ?: return false }
        val stored = book.progressRef?.let(::index)
        val fallback = book.durChapter.coerceIn(chapters.indices)
        when {
            position != null && saved != null ->
                accept(book.copy(durChapter = saved, durChapterPage = position.page), true, position.anchor)
            stored != null ->
                accept(book.copy(durChapter = stored), true, ReaderTextAnchor.parse(book.progressOffset, book.progressContext))
            book.progressRef != null || book.durChapter != fallback ->
                accept(book.copy(durChapter = fallback, durChapterPage = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN), true)
            else -> accept(book, stored = true)
        }
        return true
    }

    fun adoptAfterSourceSwitch(shelf: BookShelfEntity) = accept(shelf, stored = true)

    private fun accept(shelf: BookShelfEntity, stored: Boolean, anchor: ReaderTextAnchor? = null) {
        lastDisplayed = null
        pendingAnchor = anchor
        mutableState.value = BookReadState(
            shelf = shelf.copy(),
            chapterIndex = shelf.durChapter,
            pageIndex = shelf.durChapterPage,
            inShelf = stored,
        )
        gateway.markReading(shelf.noteUrl, shelf.entryId)
    }

    /** 重建只带上章定位符和语义锚点，目录由数据库恢复。 */
    fun position(): ReaderPosition? {
        val current = state.value
        val shelf = current.shelf ?: return null
        val ref = shelf.chapterList.getOrNull(current.chapterIndex)?.contentRef ?: return null
        val shown = lastDisplayed?.takeIf { it.ref == ref && it.chapter == current.chapterIndex && it.page == current.pageIndex }
        return ReaderPosition(ref, current.pageIndex, shown?.anchor ?: pendingAnchor)
    }

    /** 只改实时位置；不复制 [BookShelfEntity]，持久化留给 [saveProgress]。 */
    fun updateProgress(chapterIndex: Int, pageIndex: Int) {
        if (chapterIndex != state.value.chapterIndex) pendingAnchor = null
        mutableState.update { it.copy(chapterIndex = chapterIndex, pageIndex = pageIndex) }
    }

    /** 只有当前模式实际显示且与会话位置一致的页才可更新快照。此处不写库。 */
    fun pageDisplayed(visible: ReaderPageUi.Loaded) {
        val current = mutableState.value
        val chapter = current.shelf?.chapterList?.getOrNull(current.chapterIndex) ?: return
        if (visible.chapterIndex != current.chapterIndex || visible.contentRef != chapter.contentRef) return
        if (visible.pageAll <= 0) return
        val page = resolveReaderPage(current.pageIndex, visible.pageAll)
        if (visible.durPageIndex != page) return
        if (page != current.pageIndex) updateProgress(current.chapterIndex, page)
        pendingAnchor = null
        lastDisplayed = Displayed(current.chapterIndex, page, chapter.contentRef, visible.anchor)
    }

    /**
     * onPause 时再取一次已显示的页，覆盖快照观察尚未送达的最后一次翻页。
     * 目标章加载失败时沿用同一会话最后读到的位置，不改写正在重试的目标。
     * 从未成功展示正文（例如取消跨端定位）则保留库内原进度。未加书架时仓库不会插入半行。
     */
    suspend fun saveProgress(visible: ReaderPageUi.Loaded?) {
        if (visible != null) pageDisplayed(visible)
        val last = lastDisplayed ?: return
        val shelf = mutableState.value.shelf ?: return
        if (shelf.chapterList.getOrNull(last.chapter)?.contentRef != last.ref) return
        gateway.saveProgress(shelf.withDisplayed(last))
    }

    private fun BookShelfEntity.withDisplayed(last: Displayed) = copy(
        durChapter = last.chapter,
        durChapterPage = last.page,
        progressRef = last.anchor?.let { last.ref },
        progressOffset = last.anchor?.offset,
        progressContext = last.anchor?.contextSha256,
    )

    /** 以仓库返回的归属和校准信息为准，保留等待期间翻到的位置和追加的目录。 */
    suspend fun addToShelf(): Boolean {
        val current = state.value
        val shelf = withLivePosition(current)?.copy(finalDate = System.currentTimeMillis()) ?: return false
        val stored = if (shelf.entryId.isEmpty()) {
            gateway.addToShelf(lastDisplayed?.let { shelf.withDisplayed(it) } ?: shelf)
        } else {
            // 只给试读分配入架身份。旧页面不能复活已删除的书或接管新条目。
            checkNotNull(gateway.getBookWithDetails(shelf.noteUrl)?.takeIf { isSameBook(it, shelf) }) {
                "阅读的书架条目已变更"
            }
        }
        val latest = state.value.shelf ?: return false
        if (!isSameBook(latest, current.shelf)) return false
        if (latest.entryId.isBlank()) {
            // 另一入口可能已经入架。优先保留试读章节，缺章时回到该条目的已存进度。
            val displayed = lastDisplayed
            if (restore(stored, position())) {
                // 试读目标仍可重试。已读位置独立按引用对齐，以便暂停时保存。
                if (displayed != null) {
                    val index = stored.chapterList.indexOfFirst { it.contentRef == displayed.ref }
                    if (index >= 0) lastDisplayed = displayed.copy(chapter = index)
                }
            } else {
                check(restore(stored)) { "书架目录为空" }
            }
            return true
        }
        val merged = if (latest.chapterList.size > stored.chapterList.size) {
            stored.copy(chapterList = latest.chapterList)
        } else stored
        mutableState.update { it.copy(shelf = merged, inShelf = true) }
        return true
    }

    fun chapterAt(index: Int): ChapterListEntity? =
        mutableState.value.shelf?.chapterList?.getOrNull(index)

    /**
     * 按索引读一章正文，标题与 [ChapterListEntity.contentRef] 随正文一并返回。
     *
     * 三种情况返回 null：章索引越界、[ReaderSessionGateway.loadChapter] 取不到正文、正文为空。
     * 读取异常（如书源解析失败）原样上抛，由宿主按既有口径报错。
     */
    suspend fun loadChapter(index: Int): ReaderChapterText? {
        val shelf = mutableState.value.shelf ?: return null
        val chapter = shelf.chapterList.getOrNull(index) ?: return null
        return withContext(Dispatchers.IO) {
            val text = gateway.loadChapter(shelf, chapter)?.displayText ?: return@withContext null
            if (text.isEmpty()) return@withContext null
            ReaderChapterText(chapter.durChapterName, chapter.contentRef, text)
        }
    }

    /** 刷新完成后仍按原章更新页面，不改变读者的当前位置。 */
    suspend fun refreshCurrentChapter(): Int? {
        val current = state.value
        val shelf = current.shelf ?: return null
        val index = current.chapterIndex
        val chapter = chapterAt(index) ?: return null
        gateway.refreshChapter(shelf, chapter.durChapterIndex, chapter.contentRef)
        val latest = state.value.shelf ?: return null
        if (latest.noteUrl != shelf.noteUrl || latest.tag != shelf.tag) return null
        if (shelf.entryId.isNotBlank() && latest.entryId != shelf.entryId) return null
        // 试读期间入架可能改变目录顺序。
        if (latest.chapterList.getOrNull(index)?.contentRef == chapter.contentRef) return index
        return latest.chapterList.indexOfFirst { it.contentRef == chapter.contentRef }.takeIf { it >= 0 }
    }

    /** 详情页可能已经追更。即使本次被限频，也按当前条目回读已提交的目录。 */
    suspend fun appendIfAtTail(): ReaderAppendResult {
        val snapshot = mutableState.value
        val shelf = snapshot.shelf ?: return ReaderAppendResult.NotAtTail
        if (snapshot.chapterIndex != shelf.chapterList.lastIndex) return ReaderAppendResult.NotAtTail
        if (syncInFlight) return ReaderAppendResult.Skipped
        syncInFlight = true
        return try {
            val stored = gateway.getBookByUrl(shelf.noteUrl) ?: return ReaderAppendResult.Skipped
            if (!isSameBook(stored, shelf)) return ReaderAppendResult.Skipped
            val fresh = gateway.syncAndReadGrowth(shelf) ?: return ReaderAppendResult.Skipped
            val current = mutableState.value.shelf ?: return ReaderAppendResult.Skipped
            val added = fresh.chapterList.size - current.chapterList.size
            if (added <= 0 || !isSameBook(fresh, shelf) || !isSameBook(current, shelf)) {
                return ReaderAppendResult.Skipped
            }
            mutableState.update { it.copy(shelf = current.copy(chapterList = fresh.chapterList)) }
            ReaderAppendResult.Appended(added)
        } finally {
            syncInFlight = false
        }
    }

    private fun isSameBook(current: BookShelfEntity?, expected: BookShelfEntity?): Boolean =
        current != null && expected != null &&
            current.noteUrl == expected.noteUrl && current.tag == expected.tag && current.entryId == expected.entryId

    fun shelfAtCurrentPosition(): BookShelfEntity? = withLivePosition(state.value)

    private fun withLivePosition(current: BookReadState): BookShelfEntity? =
        current.shelf?.copy(
            durChapter = current.chapterIndex, durChapterPage = current.pageIndex,
            progressRef = null, progressOffset = null, progressContext = null,
        )
}
