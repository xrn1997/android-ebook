package com.ebook.book.reader

import com.ebook.common.analyze.local.ChapterContent
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSessionTest {

    private fun chapter(index: Int, tag: String = "https://a.example") = ChapterListEntity(
        noteUrl = "a.example/book/1.html",
        durChapterIndex = index,
        contentRef = "$tag/chapter/${index + 1}.html",
        durChapterName = "第${index + 1}章",
        tag = tag,
    )

    private fun shelf(
        vararg chapters: ChapterListEntity,
        durChapter: Int = 0,
        durPage: Int = 0,
        tag: String = "https://a.example",
        noteUrl: String = "a.example/book/1.html",
    ) = BookShelfEntity(
        noteUrl = noteUrl,
        tag = tag,
        durChapter = durChapter,
        durChapterPage = durPage,
    ).apply {
        bookInfo = BookInfoEntity(noteUrl = this.noteUrl, name = "书")
        chapterList = chapters.toList()
    }

    @Test
    fun `adopt 从书架取位置并派生标题与滑条`() {
        val session = ReaderSession(RecordingReaderGateway())
        session.adopt(shelf(chapter(0), chapter(1), durChapter = 1, durPage = 3))

        val state = session.state.value
        assertEquals(1, state.chapterIndex)
        assertEquals(3, state.pageIndex)
        assertEquals(2, state.chapterCount)
        assertEquals("第2章", state.chapterTitle)
        assertEquals(2f, state.sliderValue)
        assertFalse(state.inShelf)
    }

    @Test
    fun `adopt 写下阅读会话标记`() {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)

        session.adopt(shelf(chapter(0)))

        assertEquals(
            "收下哪本书就记哪本，页面不再各自补记",
            listOf("a.example/book/1.html"),
            gateway.markedNoteUrls,
        )
    }

    @Test
    fun `换源收下新条目后标记改成新书的 noteUrl`() {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), noteUrl = "a.example/book/1.html"))

        session.adoptAfterSourceSwitch(shelf(chapter(0), noteUrl = "b.example/book/2.html"))

        assertEquals(
            "换书必须重记标记，旧书标记留在残留状态",
            listOf("a.example/book/1.html", "b.example/book/2.html"),
            gateway.markedNoteUrls,
        )
    }

    private fun displayed(index: Int, page: Int) = ReaderPageUi.Loaded(
        "章", index, page, page + 1, "正文", chapter(index).contentRef, ReaderTextAnchor.at("示例正文", 2),
    )

    @Test
    fun `按键跨章时暂停只保存已显示的末块，列表到达后才保存下一章首块`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        val book = shelf(chapter(0), chapter(1), durPage = 2)
        session.adopt(book)
        val pages = FakeScrollBook(listOf(3, 4))
        val controller = ReaderScrollController(
            scope = this,
            chapterSize = { book.chapterList.size },
            chapterTitle = { book.chapterList[it].durChapterName },
            loadPage = { c, p -> pages.load(c, p)?.copy(contentRef = book.chapterList[c].contentRef) },
            onProgress = session::updateProgress,
            onScrollEdge = {},
        )
        controller.setInitData(0, 2)
        advanceUntilIdle()
        controller.onScrolledToItem(controller.flatIndexOf(ScrollItem.Block(0, 2)))
        session.pageDisplayed(requireNotNull(controller.displayedPage()))
        controller.turnNext()
        assertEquals(1, session.state.value.chapterIndex)
        assertNull(gateway.saved)
        session.saveProgress(controller.displayedPage())
        assertEquals(0, gateway.saved?.durChapter)
        assertEquals(2, gateway.saved?.durChapterPage)

        controller.onScrolledToItem(controller.flatIndexOf(ScrollItem.Title(1)))
        session.saveProgress(controller.displayedPage())
        assertEquals(1, gateway.saved?.durChapter)
        assertEquals(0, gateway.saved?.durChapterPage)
    }

    @Test
    fun `加载下一章失败后退出，持久化最后读到的页面且保留实时跳转目标`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1), chapter(2)))
        session.updateProgress(0, 0)
        session.pageDisplayed(displayed(0, 0))
        session.updateProgress(1, 4)
        session.pageDisplayed(displayed(1, 4))
        session.updateProgress(2, 0)
        session.pageDisplayed(displayed(2, 1))
        session.pageDisplayed(displayed(2, 0).copy(contentRef = "wrong"))
        assertNull("翻页只记在内存中", gateway.saved)
        session.saveProgress(null)
        assertEquals(1, gateway.saved?.durChapter)
        assertEquals(4, gateway.saved?.durChapterPage)
        assertEquals(2, gateway.saved?.progressOffset)
        assertEquals(chapter(1).contentRef, gateway.saved?.progressRef)
        assertEquals(2, session.state.value.chapterIndex)
    }

    @Test
    fun `尚未展示正文或已切换书籍时不回写旧位置`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        val original = shelf(chapter(0))
        session.adopt(original)
        session.saveProgress(null)
        assertNull(gateway.saved)
        session.pageDisplayed(displayed(0, 0))
        session.adoptAfterSourceSwitch(shelf(chapter(0), noteUrl = "b.example/book/2.html"))
        session.saveProgress(null)
        assertNull(gateway.saved)
        session.pageDisplayed(displayed(0, 0))
        session.adopt(original)
        session.saveProgress(null)
        assertNull(gateway.saved)
    }

    @Test
    fun `saveProgress 不触碰阅读会话标记`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))
        gateway.markedNoteUrls.clear()

        session.saveProgress(displayed(0, 0))

        assertTrue("进度落库与「要不要恢复」是两件事", gateway.markedNoteUrls.isEmpty())
    }

    @Test
    fun `updateProgress 只改位置，不改写 shelf 实体`() {
        val session = ReaderSession(RecordingReaderGateway())
        session.adopt(shelf(chapter(0), chapter(1)))

        session.updateProgress(1, 5)

        val state = session.state.value
        assertEquals(1, state.chapterIndex)
        assertEquals(5, state.pageIndex)
        assertEquals(0, state.shelf?.durChapter)
        assertEquals(0, state.shelf?.durChapterPage)
    }

    @Test
    fun `saveProgress 把当前位置合并进实体后落库`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        val adoptedShelf = shelf(chapter(0), chapter(1))
        session.adopt(adoptedShelf)
        session.updateProgress(1, 5)

        session.saveProgress(displayed(1, 5))

        assertEquals(1, gateway.saved?.durChapter)
        assertEquals(5, gateway.saved?.durChapterPage)
        assertEquals("a.example/book/1.html", gateway.saved?.noteUrl)
        assertNotSame(adoptedShelf, gateway.saved)
        assertNotSame(session.state.value.shelf, gateway.saved)
    }

    @Test
    fun `saveProgress 交给网关的是副本，网关改写不影响会话`() = runTest {
        val gateway = RecordingReaderGateway()
        gateway.saveMutation = { it.durChapter = 99 }
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))
        session.updateProgress(1, 2)

        session.saveProgress(displayed(1, 2))

        assertEquals(1, session.state.value.chapterIndex)
        assertEquals(0, session.state.value.shelf?.durChapter)
        // 网关拿到的确实是可被它改写的独立副本
        assertEquals(99, gateway.saved?.durChapter)
    }

    @Test
    fun `adopt 复制调用方实体，外部修改不影响会话`() {
        val session = ReaderSession(RecordingReaderGateway())
        val original = shelf(chapter(0), chapter(1))
        session.adopt(original)

        original.durChapter = 1
        original.durChapterPage = 7
        original.chapterList = emptyList()

        val state = session.state.value
        assertEquals(0, state.chapterIndex)
        assertEquals(0, state.pageIndex)
        assertEquals(2, state.chapterCount)
    }

    @Test
    fun `saveProgress 未 adopt 时是 no-op`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)

        session.saveProgress(displayed(0, 0))

        assertNull(gateway.saved)
    }

    @Test
    fun `sliderValue 不超过章数`() {
        val session = ReaderSession(RecordingReaderGateway())
        session.adopt(shelf(chapter(0), chapter(1)))

        session.updateProgress(9, 0)

        assertEquals(2f, session.state.value.sliderValue)
    }

    @Test
    fun `sliderValue 下界与有效章保持原值`() {
        val empty = ReaderSession(RecordingReaderGateway())
        empty.adopt(shelf())
        assertEquals(1f, empty.state.value.sliderValue)

        val session = ReaderSession(RecordingReaderGateway())
        session.adopt(shelf(chapter(0), chapter(1)))
        session.updateProgress(1, 0)
        assertEquals(2f, session.state.value.sliderValue)
    }

    @Test
    fun `在后台读取指定章节并返回标题、正文和定位符`() = runTest {
        val caller = Thread.currentThread()
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))

        val text = session.loadChapter(1)

        assertEquals("第2章", text?.title)
        assertEquals("https://a.example/chapter/2.html", text?.contentRef)
        // text 是展示文本：每段带 TextNormalizer.INDENT 全角缩进。
        assertEquals("　　正文", text?.text)
        assertNotSame(caller, gateway.loadThread)
        assertNull(session.loadChapter(9))
    }

    @Test
    fun `loadChapter 空正文返回 null`() = runTest {
        val gateway = RecordingReaderGateway().apply { content = ChapterContent("", emptyList()) }
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))

        assertNull(session.loadChapter(0))
    }

    @Test
    fun `openFromStore 取不到行时不改状态`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))
        gateway.detailShelf = null

        assertFalse(session.openFromStore("a.example/book/1.html", "expected"))
        assertEquals(1, gateway.markedNoteUrls.size)
        assertEquals(1, session.state.value.chapterCount)
    }

    @Test
    fun `openFromStore 命中即落定在架状态`() = runTest {
        val gateway = RecordingReaderGateway()
        val storedShelf = shelf(chapter(0), chapter(1), durChapter = 1, durPage = 2).copy(entryId = "stored")
        gateway.detailShelf = storedShelf
        val session = ReaderSession(gateway)

        assertTrue(session.openFromStore(storedShelf.noteUrl, storedShelf.entryId))
        assertEquals(listOf(storedShelf.noteUrl), gateway.markedNoteUrls)
        val state = session.state.value
        assertEquals(1, state.chapterIndex)
        assertEquals(2, state.pageIndex)
        assertTrue(state.inShelf)
    }

    @Test
    fun `迁移后进度越界按章节引用恢复，引用已丢失则从有效章节开头读`() = runTest {
        val anchor = checkNotNull(ReaderTextAnchor.at("第三章内容", 2))
        val book = shelf(chapter(42), chapter(44), durChapter = 42, durPage = 9).copy(
            entryId = "migrated", progressRef = chapter(42).contentRef,
            progressOffset = anchor.offset, progressContext = anchor.contextSha256,
        )
        val gateway = RecordingReaderGateway().apply { detailShelf = book }
        val session = ReaderSession(gateway)
        assertTrue(session.openFromStore(book.noteUrl, book.entryId))
        assertEquals(0, session.state.value.chapterIndex)
        assertEquals(anchor, session.position()?.anchor)

        gateway.detailShelf = book.copy(progressRef = "removed")
        assertTrue(session.openFromStore(book.noteUrl, book.entryId))
        assertEquals(1, session.state.value.chapterIndex)
        assertEquals(DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN, session.state.value.pageIndex)
        assertNull(session.position()?.anchor)
        gateway.detailShelf = book.copy(chapterList = emptyList())
        assertFalse(session.openFromStore(book.noteUrl, book.entryId))
    }

    @Test
    fun `恢复的章不可读时可另选章节，显示前保留旧进度且不沿用旧章锚点`() = runTest {
        val anchor = checkNotNull(ReaderTextAnchor.at("旧章节", 1))
        val book = shelf(chapter(0), chapter(1)).apply {
            entryId = "entry"
            progressRef = chapterList.first().contentRef
            progressOffset = anchor.offset
            progressContext = anchor.contextSha256
        }
        val gateway = RecordingReaderGateway().apply { detailShelf = book; content = null }
        val session = ReaderSession(gateway)
        assertTrue(session.openFromStore(book.noteUrl, book.entryId))
        assertEquals(anchor, session.position()?.anchor)
        assertNull(session.loadChapter(0))

        session.updateProgress(1, 0)
        session.saveProgress(null)
        assertNull(gateway.saved)
        assertEquals(ReaderPosition(book.chapterList[1].contentRef, 0, null), session.position())
    }

    @Test
    fun `openFromStore 存的是副本`() = runTest {
        val gateway = RecordingReaderGateway()
        val storedShelf = shelf(chapter(0), chapter(1), durChapter = 1, durPage = 2).copy(entryId = "stored")
        gateway.detailShelf = storedShelf
        val session = ReaderSession(gateway)

        assertTrue(session.openFromStore(storedShelf.noteUrl, storedShelf.entryId))
        storedShelf.durChapter = 0
        storedShelf.durChapterPage = 0
        storedShelf.chapterList = emptyList()

        val state = session.state.value
        assertNotSame(storedShelf, state.shelf)
        assertEquals(1, state.chapterIndex)
        assertEquals(2, state.pageIndex)
        assertEquals(2, state.chapterCount)
    }

    @Test
    fun `试读跳章失败后入架保留已读位置和锚点，仍能重试目标章`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))
        session.updateProgress(0, 3)
        session.pageDisplayed(displayed(0, 3))
        session.updateProgress(1, 0)

        assertTrue(session.addToShelf())
        assertEquals(0, gateway.added?.durChapter)
        assertEquals(3, gateway.added?.durChapterPage)
        assertEquals(2, gateway.added?.progressOffset)
        assertEquals(1, session.state.value.chapterIndex)
        session.saveProgress(null)
        assertEquals("added", gateway.saved?.entryId)
        assertEquals(chapter(0).contentRef, gateway.saved?.progressRef)
        assertEquals(3, gateway.saved?.durChapterPage)
    }

    @Test
    fun `addToShelf 写入当前位置并置在架`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))
        session.updateProgress(1, 4)

        assertTrue(session.addToShelf())
        assertEquals(1, gateway.added?.durChapter)
        assertEquals(4, gateway.added?.durChapterPage)
        assertTrue(session.state.value.inShelf)
    }

    @Test
    fun `addToShelf 用当前时间而不是打开时快照的 finalDate`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)).apply { finalDate = 1L })

        assertTrue(session.addToShelf())
        assertTrue("加架应写入当前时间", (gateway.added?.finalDate ?: 0L) > 1L)
    }

    @Test
    fun `addToShelf 未 adopt 时返回 false`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)

        assertFalse(session.addToShelf())
        assertNull(gateway.added)
    }

    @Test
    fun `addToShelf 挂起期间换书时返回 false 且不标记新书`() = runTest {
        val gateway = RecordingReaderGateway()
        val gate = CompletableDeferred<Unit>()
        gateway.addGate = gate
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))

        var result: Boolean? = null
        val add = launch { result = session.addToShelf() }
        runCurrent()
        // 写入已挂起在 addToShelf，此时换到另一本书。
        session.adopt(
            shelf(chapter(0), chapter(1), tag = "https://b.example", noteUrl = "b.example/book/2.html"),
        )
        gate.complete(Unit)
        add.join()

        assertEquals(false, result)
        assertEquals("a.example/book/1.html", gateway.added?.noteUrl)
        assertFalse(session.state.value.inShelf)
    }

    @Test
    fun `试读入架遇到已存目录时按章节引用重定位 缺章沿用书架进度`() = runTest {
        val stored = shelf(chapter(1), chapter(3), durChapter = 1, durPage = 2).copy(entryId = "stored")
        val gateway = RecordingReaderGateway().apply { detailShelf = stored }
        for (index in listOf(1, 2)) {
            val session = ReaderSession(gateway)
            session.adopt(shelf(chapter(0), chapter(1), chapter(2)))
            session.updateProgress(index, 4)
            val gate = CompletableDeferred<Unit>()
            gateway.refreshGate = gate
            val refresh = async { session.refreshCurrentChapter() }
            runCurrent()
            assertTrue(session.addToShelf())
            gate.complete(Unit)
            assertEquals(if (index == 1) 0 else null, refresh.await())
            val expected = if (index == 1) ReaderPosition(chapter(1).contentRef, 4, null)
                else ReaderPosition(chapter(3).contentRef, 2, null)
            assertEquals(expected, session.position())
            assertEquals(stored.entryId, session.state.value.shelf?.entryId)
        }
    }

    @Test
    fun `刷新稀疏目录的第三项时替换持久序号三并留在第三项`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(2), chapter(3)))
        session.updateProgress(2, 4)

        session.refreshCurrentChapter()
        assertEquals(ReaderPosition(chapter(3).contentRef, 4, null), session.position())
        assertEquals("a.example/book/1.html" to 3, gateway.refreshed)
    }

    @Test
    fun `刷新期间滑到下一章不跳回 回滑能看到新正文和块数`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gateway = RecordingReaderGateway().apply { refreshGate = gate }
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))
        var text = "旧"
        val scroll = ReaderScrollController(this, { 2 }, Int::toString, { chapter, page ->
            ReaderPageUi.Loaded("章", chapter, page, text.length, text)
        }, session::updateProgress, {})
        scroll.setInitData(0, 0)
        runCurrent()
        val refresh = launch { session.refreshCurrentChapter()?.let(scroll::chapterRefreshed) }
        runCurrent()
        scroll.onScrolledToItem(scroll.flatIndexOf(ScrollItem.Block(1, 0)))
        text = "新正文"
        gate.complete(Unit)
        refresh.join()
        runCurrent()
        assertEquals(1, scroll.anchorChapter)
        scroll.onScrolledToItem(scroll.flatIndexOf(ScrollItem.Block(0, 0)))
        runCurrent()
        assertEquals("新正文", scroll.displayedPage()?.text)
        assertEquals(3, scroll.blockCountOf(0))
    }

    @Test
    fun `refreshCurrentChapter 未 adopt 时返回 null`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)

        assertNull(session.refreshCurrentChapter())
        assertNull(gateway.refreshed)
    }

    @Test
    fun `未 adopt 时追更返回 NotAtTail`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)

        assertEquals(ReaderAppendResult.NotAtTail, session.appendIfAtTail())
        assertEquals(0, gateway.syncCalls)
    }

    @Test
    fun `非末章不追更且不发网络`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), chapter(1)))

        assertEquals(ReaderAppendResult.NotAtTail, session.appendIfAtTail())
        assertEquals(0, gateway.syncCalls)
    }

    @Test
    fun `末章但本地行缺失时静默跳过`() = runTest {
        val gateway = RecordingReaderGateway()
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))

        assertEquals(ReaderAppendResult.Skipped, session.appendIfAtTail())
        assertEquals(0, gateway.syncCalls)
    }

    @Test
    fun `末章但归属不符时静默跳过`() = runTest {
        val gateway = RecordingReaderGateway().apply {
            row = shelf(chapter(0), tag = "https://b.example")
        }
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), tag = "https://a.example"))

        assertEquals(ReaderAppendResult.Skipped, session.appendIfAtTail())
        assertEquals(0, gateway.syncCalls)
    }

    @Test
    fun `末章但同步没有追加时静默跳过`() = runTest {
        val gateway = RecordingReaderGateway()
        gateway.row = shelf(chapter(0))
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))

        assertEquals(ReaderAppendResult.Skipped, session.appendIfAtTail())
        assertEquals(1, gateway.syncCalls)
        assertEquals(1, session.state.value.chapterCount)
    }

    @Test
    fun `末章归属一致时追加并回读目录`() = runTest {
        val gateway = RecordingReaderGateway()
        val local = shelf(chapter(0), durChapter = 0)
        gateway.row = shelf(chapter(0))
        gateway.storedChapters = (0..2).map { chapter(it) }
        val session = ReaderSession(gateway)
        session.adopt(local)

        assertEquals(ReaderAppendResult.Appended(2), session.appendIfAtTail())
        assertEquals(3, session.state.value.chapterCount)
        assertEquals(0, session.state.value.chapterIndex)
    }

    @Test
    fun `追更回读目录期间换书时跳过且不替换目录`() = runTest {
        val gateway = RecordingReaderGateway().apply {
            row = shelf(chapter(0))
            storedChapters = (0..1).map { chapter(it) }
        }
        val gate = CompletableDeferred<Unit>()
        gateway.syncGate = gate
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0)))

        var result: ReaderAppendResult? = null
        val append = launch { result = session.appendIfAtTail() }
        runCurrent()
        // 追更返回前换书。
        val otherShelf = shelf(
            chapter(0, tag = "https://b.example"),
            chapter(1, tag = "https://b.example"),
            chapter(2, tag = "https://b.example"),
            tag = "https://b.example",
            noteUrl = "b.example/book/2.html",
        )
        session.adopt(otherShelf)
        gate.complete(Unit)
        append.join()

        assertEquals(ReaderAppendResult.Skipped, result)
        val state = session.state.value
        assertEquals("b.example/book/2.html", state.shelf?.noteUrl)
        assertEquals(3, state.chapterCount)
    }

    @Test
    fun `追更单飞时第二次直接跳过`() = runTest {
        val gateway = RecordingReaderGateway()
        val gate = CompletableDeferred<Unit>()
        gateway.syncGate = gate
        gateway.row = shelf(chapter(0))
        val session = ReaderSession(gateway)
        session.adopt(shelf(chapter(0), durChapter = 0))

        val first = launch { session.appendIfAtTail() }
        runCurrent()
        assertEquals(ReaderAppendResult.Skipped, session.appendIfAtTail())
        assertEquals(1, gateway.syncCalls)
        gate.complete(Unit)
        first.join()
    }

    @Test
    fun `换源后整体替换书架并把位置复位到新条目`() {
        val session = ReaderSession(RecordingReaderGateway())
        session.adopt(shelf(chapter(0), durChapter = 0))
        val newShelf = shelf(chapter(0), chapter(1), durChapter = 1, durPage = 0, tag = "https://b.example")

        session.adoptAfterSourceSwitch(newShelf)

        val state = session.state.value
        assertEquals(newShelf, state.shelf)
        assertNotSame(newShelf, state.shelf)
        assertEquals(1, state.chapterIndex)
        assertEquals(0, state.pageIndex)
        assertTrue(state.inShelf)
    }
}

internal class RecordingReaderGateway : ReaderSessionGateway {
    var detailShelf: BookShelfEntity? = null
    var row: BookShelfEntity? = null
    var storedChapters: List<ChapterListEntity> = emptyList()
    var content: ChapterContent? = ChapterContent("", listOf("正文"))
    var refreshGate: CompletableDeferred<Unit>? = null
    var syncGate: CompletableDeferred<Unit>? = null
    var addGate: CompletableDeferred<Unit>? = null
    var saveMutation: ((BookShelfEntity) -> Unit)? = null
    var saved: BookShelfEntity? = null
    var added: BookShelfEntity? = null
    var refreshed: Pair<String, Int>? = null
    var syncCalls = 0
    lateinit var loadThread: Thread

    /** 阅读会话标记的写入记录：顺序即调用顺序。 */
    val markedNoteUrls = mutableListOf<String>()

    override fun markReading(noteUrl: String, entryId: String) {
        markedNoteUrls += noteUrl
    }

    override fun clearReading(noteUrl: String?, entryId: String) = Unit

    override suspend fun findEntryUrl(entryId: String) =
        (detailShelf ?: row)?.takeIf { it.entryId == entryId }?.noteUrl

    override suspend fun getBookWithDetails(noteUrl: String) = (detailShelf ?: row)?.takeIf { it.noteUrl == noteUrl }
    override suspend fun getBookByUrl(noteUrl: String) = row
    override suspend fun saveProgress(shelf: BookShelfEntity) {
        saved = shelf
        saveMutation?.invoke(shelf)
    }
    override suspend fun loadChapter(shelf: BookShelfEntity, chapter: ChapterListEntity): ChapterContent? {
        loadThread = Thread.currentThread()
        return content
    }
    override suspend fun refreshChapter(shelf: BookShelfEntity, index: Int, contentRef: String) {
        refreshed = shelf.noteUrl to index
        refreshGate?.await()
    }
    override suspend fun syncAndReadGrowth(shelf: BookShelfEntity): BookShelfEntity? {
        syncCalls++
        syncGate?.await()
        return row?.copy(chapterList = storedChapters)
    }
    override suspend fun switchSource(shelf: BookShelfEntity, target: SearchBookEntity): Result<BookShelfEntity> =
        error("未安排换源")
    override suspend fun addToShelf(shelf: BookShelfEntity): BookShelfEntity {
        added = shelf
        addGate?.await()
        return detailShelf ?: shelf.copy(entryId = "added")
    }
}
