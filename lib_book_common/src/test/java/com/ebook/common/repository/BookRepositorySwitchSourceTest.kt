package com.ebook.common.repository

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterReader
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.RecordingBookParser
import com.ebook.common.domain.CommentKey
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 失败用例验证写入前的守卫。Fake DAO 不模拟事务回滚。 */
class BookRepositorySwitchSourceTest {

    private companion object {
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"

        const val OLD_URL = "a.example/book/1.html"
        const val NEW_URL = "b.example/book/99.html"
        const val BOOK_NAME = "斗破苍穹"
        const val BOOK_AUTHOR = "天蚕土豆"
    }

    /** 章文件按用例隔离：换源不删旧章文件的断言要看真目录 */
    @get:Rule
    val booksRoot = TemporaryFolder()

    private lateinit var daos: FakeDaos
    private lateinit var store: BookStore
    private lateinit var manager: FakeBookSourceManager
    private lateinit var repository: BookRepository

    @Before
    fun setUp() {
        daos = FakeDaos()
        store = BookStore(booksRoot.root)
        manager = FakeBookSourceManager()
        repository = newRepository(manager)
    }

    private fun newRepository(sources: FakeBookSourceManager): BookRepository = BookRepository(
        bookShelfDao = daos.shelf,
        bookInfoDao = daos.info,
        chapterListDao = daos.chapter,
        bookGroupDao = daos.group,
        downloadChapterDao = daos.download,
        // 换源路径不读正文，reader 一律用不上
        chapterReaders = emptyMap<BookFormat, ChapterReader>(),
        sourceResolver = sources,
        bookStore = store,
        contentCache = ChapterContentCache(capacity = 3),
        transactions = DirectTransactionRunner,
    )

    private fun chapters(source: String, url: String, count: Int) = List(count) { index ->
        ChapterListEntity(
            noteUrl = url,
            durChapterIndex = index,
            contentRef = "$source/chapter/${index + 1}.html",
            durChapterName = "第${index + 1}章",
            tag = source,
        )
    }

    private fun parserOf(
        sourceUrl: String,
        noteUrl: String,
        chapterCount: Int,
        carryBookInfo: Boolean = true,
    ): RecordingBookParser {
        val withInfo = BookShelfEntity(noteUrl = noteUrl, tag = sourceUrl).apply {
            bookInfo = BookInfoEntity(name = BOOK_NAME, author = BOOK_AUTHOR, noteUrl = noteUrl)
        }
        return RecordingBookParser(
            ownedSourceUrl = sourceUrl,
            bookInfoResult = withInfo,
            chapterListData = withInfo.copy(
                chapterList = chapters(sourceUrl, noteUrl, chapterCount),
                bookInfo = withInfo.bookInfo.takeIf { carryBookInfo },
            ),
        )
    }

    private fun givenNewSource(chapterCount: Int, noteUrl: String = NEW_URL) {
        manager.putParser(SOURCE_B, parserOf(SOURCE_B, noteUrl, chapterCount))
    }

    private suspend fun seedShelf(
        chapterCount: Int,
        durChapter: Int,
        matchName: String? = null,
        matchAuthor: String? = null,
        noteUrl: String = OLD_URL,
        source: String = SOURCE_A,
    ): BookShelfEntity {
        val shelf = BookShelfEntity(
            noteUrl = noteUrl,
            tag = source,
            durChapter = durChapter,
            durChapterPage = 4,
            finalDate = 1_700_000_000_000,
            matchName = matchName,
            matchAuthor = matchAuthor,
        ).apply {
            bookInfo = BookInfoEntity(name = BOOK_NAME, author = BOOK_AUTHOR, noteUrl = noteUrl)
            chapterList = chapters(source, noteUrl, chapterCount)
        }
        return repository.addToShelf(shelf)
    }

    private fun candidate() = SearchBookEntity(
        noteUrl = NEW_URL,
        name = BOOK_NAME,
        author = BOOK_AUTHOR,
        tag = SOURCE_B,
        origin = "B 站",
    )

    @Test
    fun `目录变短时进度截到末章`() = runTest {
        val old = seedShelf(chapterCount = 6, durChapter = 4)
        givenNewSource(chapterCount = 3)
        val shorter = repository.switchSource(old, candidate()).getOrThrow()
        assertEquals(2, shorter.durChapter)
        assertEquals(2, repository.getBookByUrl(NEW_URL)?.durChapter)
    }

    @Test
    fun `换到空目录时保留原书进度和下载任务`() = runTest {
        val old = seedShelf(chapterCount = 6, durChapter = 4)
        givenNewSource(chapterCount = 0)
        val chapter = old.chapterList.first().contentRef
        daos.download.insert(DownloadChapterEntity(noteUrl = OLD_URL, tag = SOURCE_A, durChapterUrl = chapter))

        assertTrue(repository.switchSource(old, candidate()).isFailure)
        val kept = checkNotNull(repository.getBookWithDetails(OLD_URL))
        assertEquals(old.entryId, kept.entryId)
        assertEquals(4, kept.durChapter)
        assertEquals(chapter, daos.download.getByNoteUrl(OLD_URL).single().durChapterUrl)
        assertNull(repository.getBookByUrl(NEW_URL))
    }

    @Test
    fun `目录变长时保留章节和最后阅读时间 重置页码`() = runTest {
        val old = seedShelf(chapterCount = 4, durChapter = 2)
        givenNewSource(chapterCount = 6)

        val next = repository.switchSource(old, candidate()).getOrThrow()
        assertEquals(old.durChapter, next.durChapter)
        assertEquals(DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN, next.durChapterPage)
        assertEquals(old.finalDate, next.finalDate)
        assertEquals(old.finalDate, repository.getBookByUrl(NEW_URL)?.finalDate)
    }

    @Test
    fun `匹配信息随条目带过去，评论桶不因换源漂移`(): Unit = runTest {
        val old = seedShelf(
            chapterCount = 60,
            durChapter = 3,
            matchName = "斗破苍穹（校对）",
            matchAuthor = "天蚕土豆",
        )
        givenNewSource(chapterCount = 60)

        val newShelf = repository.switchSource(old, candidate()).getOrThrow()

        assertEquals("新源书名不同也按用户校准过的写法算键", "斗破苍穹（校对）", newShelf.matchName)
        val primary = repository.getBookMatch(NEW_URL).primaryKey
        assertEquals(
            CommentKey.compute("斗破苍穹（校对）", "天蚕土豆"),
            primary,
        )
    }

    // ===== 3/4. 落库范围与关联键吸收 =====

    @Test
    fun `新条目整本落库而旧条目四张表都删净`(): Unit = runTest {
        val old = seedShelf(chapterCount = 3, durChapter = 1)
        givenNewSource(chapterCount = 3)

        repository.switchSource(old, candidate()).getOrThrow()

        // 新条目：书架行 + book_info + 3 章目录都在
        assertNotNull(daos.shelf.getBookByUrl(NEW_URL))
        assertEquals(BOOK_NAME, daos.info.getBookInfoByUrl(NEW_URL)?.name)
        assertEquals(3, daos.chapter.getChaptersForBook(NEW_URL).size)
        assertTrue(daos.chapter.getChaptersForBook(NEW_URL).all { it.noteUrl == NEW_URL })
        // 旧条目：一行都不留——留着就是「书架上看不见、又删不掉」的孤儿行
        assertNull(daos.shelf.getBookByUrl(OLD_URL))
        assertNull(daos.info.getBookInfoByUrl(OLD_URL))
        assertEquals(
            "chapter_list 按 note_url 归属，留着等于保留一本不在书架的书",
            emptyList<ChapterListEntity>(),
            daos.chapter.getChaptersForBook(OLD_URL),
        )
        assertEquals(emptyList<BookGroupEntity>(), daos.group.getAllForNoteUrl(OLD_URL))
    }

    @Test
    fun `旧条目身上的关联键被新条目吸收`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 1)
        // 旧条目历次合并攒下的 secondary 键（评论并集的来源），换源前挂在自己身上
        daos.group.addSecondary(BookGroupEntity(commentKey = "ck1:legacy", noteUrl = OLD_URL, isPrimary = false))
        givenNewSource(chapterCount = 8)

        repository.switchSource(old, candidate()).getOrThrow()

        val match = repository.getBookMatch(NEW_URL)
        assertTrue("ck1:legacy" in match.associatedKeys)
        assertEquals(CommentKey.compute(BOOK_NAME, BOOK_AUTHOR), match.primaryKey)
        assertEquals("旧条目名下不再留任何键行", emptyList<BookGroupEntity>(), daos.group.getAllForNoteUrl(OLD_URL))
    }

    @Test
    fun `换源解析期间加入目标书不能覆盖该书或移除原书`() = runTest {
        val old = seedShelf(3, 1)
        val parser = parserOf(SOURCE_B, NEW_URL, 4)
        manager.putParser(SOURCE_B, object : BookParser by parser {
            override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity {
                seedShelf(6, 5, noteUrl = NEW_URL, source = SOURCE_B)
                return parser.getBookInfo(bookShelf)
            }
        })

        val result = repository.switchSource(old, candidate())
        assertTrue(result.exceptionOrNull() is BookAlreadyOnShelfException)
        assertEquals(5, repository.getBookByUrl(NEW_URL)?.durChapter)
        assertEquals(old.entryId, repository.getBookByUrl(OLD_URL)?.entryId)
    }

    // ===== 5. 失败窗口 =====

    @Test
    fun `目标源取不到解析器时失败且书架未被改动`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        // 库里没有 SOURCE_B 那一行（用户删了那个源）→ resolveSource 返回 Missing（适配器压回 null）
        manager.putParser(SOURCE_A, parserOf(SOURCE_A, OLD_URL, chapterCount = 5))

        val result = repository.switchSource(old, candidate())

        val error = result.exceptionOrNull()
        assertTrue("取不到源要报成书源失效，而不是含糊的失败", error is BookSourceNotFoundException)
        assertEquals(SOURCE_B, (error as BookSourceNotFoundException).sourceUrl)
        assertNotNull("旧条目必须还在书架上", daos.shelf.getBookByUrl(OLD_URL))
        assertNull("一行新数据都不该写进去", daos.shelf.getBookByUrl(NEW_URL))
        assertEquals(emptyList<BookGroupEntity>(), daos.group.getAllForNoteUrl(NEW_URL))
    }

    @Test
    fun `新源拉取抛异常时失败且旧行仍在`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        val failure = IOException("解析异常")
        manager.putParser(SOURCE_B, FailingParser(failure))

        val result = repository.switchSource(old, candidate())

        assertSame(failure, result.exceptionOrNull())
        assertEquals(old, repository.getBookWithDetails(OLD_URL))
        assertNull(repository.getBookByUrl(NEW_URL))
        assertTrue(daos.group.getAllForNoteUrl(NEW_URL).isEmpty())
    }

    @Test
    fun `新源解不出书籍信息时放弃换源，旧条目仍在`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        val parser = parserOf(SOURCE_B, NEW_URL, chapterCount = 5, carryBookInfo = false)
        manager.putParser(SOURCE_B, parser)

        val result = repository.switchSource(old, candidate())

        assertTrue("已取到缺少书籍信息的目录", parser.chapterListCalls.isNotEmpty())
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(old, repository.getBookWithDetails(OLD_URL))
        assertNull(repository.getBookWithDetails(NEW_URL))
    }

    @Test
    fun `换源途中取消原样上抛而不是转成失败`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        val cancellation = CancellationException("取消换源")
        manager.putParser(SOURCE_B, FailingParser(cancellation))

        val error = runCatching { repository.switchSource(old, candidate()) }.exceptionOrNull()

        assertSame(cancellation, error)
        assertNotNull("取消不是一次换源，旧条目完好", daos.shelf.getBookByUrl(OLD_URL))
        assertNull(daos.shelf.getBookByUrl(NEW_URL))
    }

    // ===== 6. 非法入参 =====

    @Test
    fun `本地书没有书源可换，直接失败而不报成源失效`(): Unit = runTest {
        val local = BookShelfEntity(
            noteUrl = "local-md5",
            tag = BookShelfEntity.LOCAL_TAG,
            bookFormat = "TXT",
            durChapter = 7,
        )

        val result = repository.switchSource(local, candidate())

        val error = result.exceptionOrNull()
        assertTrue("本地书是入参不合法，不是「书源被删了」", error is IllegalArgumentException)
        assertEquals(
            "loc_book 一律不查 book_source 表，不该被问起",
            emptyList<String>(),
            manager.parserForCalls,
        )
    }

    @Test
    fun `换源目标就是当前条目时拒绝，否则会把自己删掉`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        givenNewSource(chapterCount = 5, noteUrl = OLD_URL)

        val result = repository.switchSource(old, candidate().copy(noteUrl = OLD_URL, tag = SOURCE_B))

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertNotNull("先插新后删旧在同一条目上会让这本书消失，必须挡住", daos.shelf.getBookByUrl(OLD_URL))
    }

    @Test
    fun `目标已在书架上时拒绝换源，两本书的进度都不被改动`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        seedShelf(20, 12, noteUrl = NEW_URL, source = SOURCE_B)
        givenNewSource(chapterCount = 8)

        val result = repository.switchSource(old, candidate())

        val error = result.exceptionOrNull()
        assertTrue(
            "要报成「这本书已在书架上」这种说得出人话的失败，而不是含糊的失败",
            error is BookAlreadyOnShelfException,
        )
        assertEquals(NEW_URL, (error as BookAlreadyOnShelfException).noteUrl)
        assertEquals(
            "B 的进度不许被 A 映射过来的章序号覆盖掉（REPLACE 是整行替换）",
            12,
            daos.shelf.getBookByUrl(NEW_URL)?.durChapter,
        )
        assertEquals("A 也还在架上，换源一笔都没做成", 2, daos.shelf.getBookByUrl(OLD_URL)?.durChapter)
        assertEquals(
            "B 原有的目录行不能被 A 的新目录混进来（content_ref 主键不同，谁也不覆盖谁）",
            20,
            daos.chapter.getChaptersForBook(NEW_URL).size,
        )
        assertEquals(
            "既然拒绝了，就不该为目标源发那次详情/目录解析",
            emptyList<String>(),
            manager.parserForCalls,
        )
    }

    // ===== 7. 事件 =====

    @Test
    fun `未入架试读换源只新增目标书并返回实际入架版本`() = runTest {
        val reading = BookShelfEntity(noteUrl = OLD_URL, tag = SOURCE_A, durChapter = 3)
        givenNewSource(chapterCount = 2)
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent()

        val switched = repository.switchSource(reading, candidate()).getOrThrow()
        runCurrent()

        assertEquals(1, switched.durChapter)
        assertTrue(switched.entryId.isNotBlank())
        assertEquals(repository.getBookWithDetails(NEW_URL), switched)
        assertEquals(switched, (events.single() as BookShelfEvent.Added).bookShelf)
    }

    @Test
    fun `已删除的在架快照和旧地址已入架的试读快照均不能替换现有书`() = runTest {
        val old = seedShelf(chapterCount = 3, durChapter = 2)
        givenNewSource(chapterCount = 4)
        repository.removeFromShelf(old)
        assertTrue(repository.switchSource(old, candidate()).isFailure)
        assertNull(repository.getBookByUrl(NEW_URL))

        val current = seedShelf(chapterCount = 1, durChapter = 0)
        assertTrue(repository.switchSource(old.copy(entryId = ""), candidate()).isFailure)
        assertEquals(current, repository.getBookWithDetails(OLD_URL))
        assertNull(repository.getBookByUrl(NEW_URL))
    }

    @Test
    fun `换源成功先发 Removed 旧条目再发 Added 新条目`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 1)
        givenNewSource(chapterCount = 8)
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent() // 先让订阅者完成订阅（SharedFlow 无 replay，晚订阅会丢事件）

        repository.switchSource(old, candidate())
        runCurrent()

        assertEquals("换源只该发两个事件（seed 在订阅之前，不计入）", 2, events.size)
        assertEquals(listOf(OLD_URL), events.filterIsInstance<BookShelfEvent.Removed>().map { it.bookShelf.noteUrl })
        assertEquals(listOf(NEW_URL), events.filterIsInstance<BookShelfEvent.Added>().map { it.bookShelf.noteUrl })
        assertTrue("顺序是「先撤旧后补新」", events.first() is BookShelfEvent.Removed)
        assertTrue(events.last() is BookShelfEvent.Added)
    }

    @Test
    fun `同地址重新入架不能认领上个书源遗留的无标识缓存`() = runTest {
        val first = seedShelf(chapterCount = 2, durChapter = 0)
        repository.removeFromShelf(first)
        val location = BookLocation(OLD_URL, BookFormat.NETWORK, SOURCE_A)
        store.writeChapter(location, 0, listOf("旧版残留"))

        val second = repository.addToShelf(first.copy(tag = SOURCE_B))
        val chapter = second.chapterList.first()
        assertFalse(store.hasChapter(location.copy(sourceUrl = SOURCE_B), chapter.durChapterIndex, chapter.contentRef))
    }

    @Test
    fun `切回旧源只复用同位置同定位符的副本 未标明归属的旧文件留在原目录`() = runTest {
        val old = seedShelf(chapterCount = 3, durChapter = 1)
        val location = BookLocation(OLD_URL, BookFormat.NETWORK, SOURCE_A)
        val (first, second, third) = old.chapterList
        store.writeChapter(location, 0, listOf("旧版缓存"))
        assertTrue(store.hasChapter(location, 0, first.contentRef))
        store.loadNetworkChapter(location, 1, second.contentRef, false) { listOf("第二章") }
        store.loadNetworkChapter(location, 2, third.contentRef, false) { listOf("第三章") }
        givenNewSource(chapterCount = 5)
        val other = repository.switchSource(old, candidate()).getOrThrow()

        val reordered = old.copy(chapterList = listOf(
            second.copy(durChapterIndex = 0), first.copy(durChapterIndex = 1), third,
        ))
        manager.putParser(SOURCE_A, RecordingBookParser(SOURCE_A, reordered))
        repository.switchSource(other, candidate().copy(noteUrl = OLD_URL, tag = SOURCE_A)).getOrThrow()

        val reopened = BookStore(booksRoot.root)
        assertTrue(reopened.chapterFile(location, 0).isFile)
        assertFalse(reopened.hasChapter(location, 0, second.contentRef))
        assertFalse(reopened.hasChapter(location, 1, first.contentRef))
        assertEquals(listOf("第三章"), reopened.readParagraphs(location, 2, third.contentRef))
    }

    // ===== 9. 旧条目的下载任务一并删净（不留孤儿） =====

    // 任务里的章节地址属于旧站，换源时清除，避免遗留进度和误抓正文。
    @Test
    fun `换源后旧条目名下的下载任务一行不留`(): Unit = runTest {
        val old = seedShelf(chapterCount = 5, durChapter = 2)
        daos.download.insertAll(
            listOf(
                DownloadChapterEntity(
                    noteUrl = OLD_URL,
                    durChapterIndex = 3,
                    durChapterUrl = "$SOURCE_A/chapter/4.html",
                    durChapterName = "第4章",
                    tag = SOURCE_A,
                    bookName = BOOK_NAME,
                ),
                DownloadChapterEntity(
                    noteUrl = OLD_URL,
                    durChapterIndex = 4,
                    durChapterUrl = "$SOURCE_A/chapter/5.html",
                    durChapterName = "第5章",
                    tag = SOURCE_A,
                    bookName = BOOK_NAME,
                ),
            )
        )
        // 另一本无关的书也在下载：换源不该顺手清掉别人的队列
        daos.download.insert(
            DownloadChapterEntity(
                noteUrl = "other.example/book/1.html",
                durChapterIndex = 0,
                durChapterUrl = "https://c.example/chapter/1.html",
                tag = "https://c.example",
                bookName = "另一本",
            )
        )
        givenNewSource(chapterCount = 8)

        repository.switchSource(old, candidate()).getOrThrow()

        assertEquals(
            "旧 noteUrl 的任务服务再也取不到，留着只会成为幽灵分组与不归零的角标",
            0,
            daos.download.countFor(OLD_URL),
        )
        assertEquals("别的书的队列不受影响", 1, daos.download.countFor("other.example/book/1.html"))
    }

    private class FailingParser(private val failure: Exception) : BookParser by RecordingBookParser(SOURCE_B) {
        override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity = throw failure
    }
}
