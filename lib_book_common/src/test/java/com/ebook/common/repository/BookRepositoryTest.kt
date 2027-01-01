package com.ebook.common.repository

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.analyze.local.ChapterReader
import com.ebook.common.analyze.local.TxtSourceReader
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.RecordingBookParser
import com.ebook.common.domain.CommentKey
import com.ebook.common.store.BookStore
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.ChapterListEntity
import com.ebook.source.analyze.BookParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class BookRepositoryTest {

    /** 补章用例会真的写章文件，根目录按用例隔离，避免用例之间互相看见 */
    @get:Rule
    val booksRoot = TemporaryFolder()

    private val sources = FakeBookSourceManager()
    private lateinit var daos: FakeDaos
    private lateinit var store: BookStore
    private lateinit var repository: BookRepository

    @Before
    fun setUp() {
        daos = FakeDaos()
        store = BookStore(booksRoot.root)
        repository = newRepository()
    }

    private fun newRepository(
        shelf: BookShelfDao = daos.shelf,
        transactions: WriteTransactionRunner = DirectTransactionRunner,
    ) = BookRepository(
        shelf, daos.info, daos.chapter, daos.group, daos.download,
        chapterReaders = mapOf(BookFormat.TXT to TxtSourceReader(store), BookFormat.NETWORK to FakeChapterReader()),
        sourceResolver = sources,
        bookStore = store,
        transactions = transactions,
    )

    // ===== 级联写入 / 清理 =====

    @Test
    fun `addToShelf 级联写入并回填 noteUrl 关联`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹") // noteUrl 故意留空，验证回填
            chapterList = listOf(
                ChapterListEntity(contentRef = "http://a/1", durChapterIndex = 0),
                ChapterListEntity(contentRef = "http://a/2", durChapterIndex = 1),
            )
        }

        repository.addToShelf(shelf)

        // bookInfo 落库且 noteUrl 被回填为书架 noteUrl
        assertEquals("斗破苍穹", daos.info.getBookInfoByUrl("http://book")?.name)
        // 书架落库
        assertEquals("http://book", daos.shelf.getBookByUrl("http://book")?.noteUrl)
        // 章节落库且每章 noteUrl 被回填
        val chapters = daos.chapter.getChaptersForBook("http://book")
        assertEquals(2, chapters.size)
        assertTrue(chapters.all { it.noteUrl == "http://book" })
        // M2：book_group 关联行写入，commentKey 由书名算出
        val groupRows = daos.group.storedValues()
        assertEquals(1, groupRows.size)
        assertEquals(CommentKey.compute("斗破苍穹", ""), groupRows[0].commentKey)
        assertEquals("http://book", groupRows[0].noteUrl)
    }

    @Test
    fun `重复入架只读当前版本 保留校准评论关联和阅读锚点`() = runTest {
        val incoming = BookShelfEntity(
            noteUrl = "书", tag = "源", bookInfo = BookInfoEntity(name = "原名"),
            chapterList = listOf(ChapterListEntity(contentRef = "第一章")),
        )
        val added = repository.addToShelf(incoming)
        repository.saveProgress(added.copy(durChapterPage = 8, progressRef = "第一章", progressOffset = 42))
        val match = repository.getBookMatch(added.noteUrl)
        val old = match.primaryKey
        val primary = repository.updateMatchMeta(match, "校准书名", "作者")
        val current = checkNotNull(repository.getBookWithDetails(added.noteUrl))
        assertEquals(current, repository.addToShelf(incoming.copy(chapterList = emptyList())))
        val conflict = runCatching { repository.addToShelf(incoming.copy(tag = "其他源")) }
        assertEquals("书", (conflict.exceptionOrNull() as? BookAlreadyOnShelfException)?.noteUrl)
        assertEquals(current, repository.getBookWithDetails(added.noteUrl))

        daos.group.insert(BookGroupEntity(old, added.noteUrl, isPrimary = true))
        repository.reconcileContentStore()
        val rows = daos.group.getAllForNoteUrl(added.noteUrl)
        assertEquals(primary, rows.single { it.isPrimary }.commentKey)
        assertEquals(old, rows.single { !it.isPrimary }.commentKey)
    }

    @Test
    fun `拒绝同书中的重复定位符 另一书可以独立使用这个地址`() = runTest {
        val row = ChapterListEntity(contentRef = "共享地址")
        val book = BookShelfEntity(noteUrl = "甲", bookInfo = BookInfoEntity(name = "书"), chapterList = listOf(row))
        val stored = repository.addToShelf(book)
        val other = book.copy(noteUrl = "乙")
        assertTrue(runCatching { repository.addToShelf(other.copy(chapterList = listOf(row, row))) }.isFailure)
        assertNull(repository.getBookWithDetails(other.noteUrl))
        repository.addToShelf(other)
        assertEquals(stored, repository.getBookWithDetails(book.noteUrl))
        assertEquals("乙", daos.chapter.getChaptersForBook("乙").single().noteUrl)
    }

    @Test
    fun `迟到的目录和进度不能写入已移除或同址重加的书`() = runTest {
        val old = repository.addToShelf(BookShelfEntity(noteUrl = "书", tag = "源", bookInfo = BookInfoEntity(name = "甲")))
        val remote = old.copy(chapterList = listOf(ChapterListEntity(contentRef = "新增")))
        sources.putParser(old.tag, RecordingBookParser(old.tag, remote))
        repository.removeFromShelf(old)
        assertEquals(ChapterSyncResult.StaleEntry, repository.syncChaptersFromSource(old, force = true))
        assertTrue(daos.chapter.getChaptersForBook(old.noteUrl).isEmpty())

        val fresh = repository.addToShelf(old.copy(bookInfo = BookInfoEntity(name = "乙", finalRefreshData = 1)))
        assertEquals(ChapterSyncResult.StaleEntry, repository.syncChaptersFromSource(old, force = true))
        repository.saveProgress(old.copy(durChapterPage = 42))
        assertEquals(fresh, repository.getBookWithDetails(old.noteUrl))
    }

    @Test
    fun `抓目录期间同址同源重加时不交付新书的更长目录`() = runTest {
        // 0 会在入架时替换为当前时间。明确让本次请求通过限频，进入解析器。
        val first = repository.addToShelf(BookShelfEntity(
            noteUrl = "书", tag = "源", bookInfo = BookInfoEntity(name = "甲", finalRefreshData = 1L),
            chapterList = listOf(ChapterListEntity(contentRef = "一")),
        ))
        val longer = first.copy(chapterList = first.chapterList + ChapterListEntity(
            noteUrl = "书", tag = "源", contentRef = "二", durChapterIndex = 1,
        ))
        val parser = RecordingBookParser(first.tag, chapterListData = longer)
        sources.putParser(first.tag, object : BookParser by parser {
            override suspend fun getChapterList(bookShelf: BookShelfEntity) = parser.getChapterList(bookShelf).also {
                repository.removeFromShelf(first)
                repository.addToShelf(longer)
            }
        })
        assertNull(repository.syncAndReadGrowth(first))
        assertEquals(1, parser.chapterListCalls.size)
        val latest = requireNotNull(repository.getBookWithDetails(first.noteUrl))
        assertTrue(latest.entryId != first.entryId)
        assertEquals(2, latest.chapterList.size)
    }

    @Test
    fun `计数后同址重加时按最后读到的条目复核目录增长`() = runTest {
        val first = repository.addToShelf(BookShelfEntity(
            noteUrl = "书", tag = "源", bookInfo = BookInfoEntity(name = "甲"),
            chapterList = listOf(ChapterListEntity(contentRef = "一")),
        ))
        val extra = ChapterListEntity(noteUrl = "书", tag = "源", contentRef = "二", durChapterIndex = 1)
        daos.chapter.insertAll(listOf(extra))
        val changed = newRepository(object : BookShelfDao by daos.shelf {
            override suspend fun getBookFullInfoByUrl(noteUrl: String): BookShelfFullInfo? {
                repository.removeFromShelf(first)
                repository.addToShelf(first.copy(chapterList = first.chapterList + extra))
                return daos.shelf.getBookFullInfoByUrl(noteUrl)
            }
        })
        assertNull(changed.syncAndReadGrowth(first))
        val latest = requireNotNull(repository.getBookWithDetails(first.noteUrl))
        assertTrue(latest.entryId != first.entryId)
        assertEquals(2, latest.chapterList.size)
    }

    @Test
    fun `旧校准页不能修改同址重加条目的匹配名或关联键`() = runTest {
        val book = BookShelfEntity(noteUrl = "书", bookInfo = BookInfoEntity(name = "原名"))
        suspend fun addAndMatch(): BookMatch {
            repository.addToShelf(book)
            val initial = repository.getBookMatch(book.noteUrl)
            assertEquals("原名", initial.name)
            repository.updateMatchMeta(initial, "新名", "作者")
            return repository.getBookMatch(book.noteUrl)
        }
        val old = addAndMatch()
        repository.removeFromShelf(checkNotNull(repository.getBookByUrl(book.noteUrl)))
        val fresh = addAndMatch()
        val associated = fresh.associatedKeys.single()

        val save = runCatching { repository.updateMatchMeta(old, "旧名", "作者") }
        val remove = runCatching { repository.splitBook(old, associated) }
        assertTrue(save.isFailure)
        assertTrue(remove.isFailure)
        assertEquals("新名", repository.getBookByUrl(book.noteUrl)?.matchName)
        assertEquals(fresh, repository.getBookMatch(book.noteUrl))
    }

    @Test
    fun `先开始的进度保存被挂起时 最后一次回读依然生效`() = runTest {
        val entry = repository.addToShelf(BookShelfEntity(noteUrl = "书", bookInfo = BookInfoEntity(name = "样书")))
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val gated = newRepository(object : BookShelfDao by daos.shelf {
            override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity? {
                if (started.complete(Unit)) resume.await()
                return daos.shelf.getBookByUrl(noteUrl)
            }
        })
        val forward = launch { gated.saveProgress(entry.copy(durChapterPage = 8)) }
        started.await()
        val requested = entry.copy(durChapterPage = 2)
        val back = launch { gated.saveProgress(requested) }
        runCurrent()
        requested.durChapterPage = 5
        resume.complete(Unit)
        forward.join()
        back.join()
        assertEquals(2, repository.getBookByUrl(entry.noteUrl)?.durChapterPage)
    }

    /**
     * 「一个书架条目」在四张表里的总行数，供事务边界取样。
     *
     * 取的是假件内存表的即期行数（`storedValues()` 是同步的），因此能在 block 进入与返回的
     * 那一刻各读一次——换成 suspend 查询就得排队到事务之外，测不到窗口内的事实。
     */
    private fun entryRowCount(): Int =
        daos.info.storedValues().size + daos.shelf.storedValues().size +
            daos.chapter.storedValues().size + daos.group.storedValues().size

    /**
     * 加书架的原子性：一个条目的四张表收进**一次**写事务，且 `Added` 事件在事务返回后才发。
     *
     * 事务外顺序写四张表时，读方能在窗口里看到「book_info、book_shelf 都在，chapter_list 还是空的」
     * 这种半截条目。`getShelfSummaries` 正是书架的读路径，于是「刚加的那本 100 章还是 0 章」
     * 取决于那一瞬间有没有人路过 —— `module_book` 的 `ReadingProgressFlowTest` 里
     * 「读至 第100章」偶发为 null，就是轮询者挤进了这个窗口（不是被落点钳制抹掉的）。
     *
     * 断言取样的是 block **进入时**与**返回时**的库内行数：只数「事务跑了几次」证明不了
     * 写落在事务**里面**，而落在外面才是这次要根治的东西。
     */
    @Test
    fun `addToShelf 把整个条目收进一次写事务并在提交后才发事件`() : Unit = runTest {
        val events = mutableListOf<BookShelfEvent>()
        var runs = 0
        var rowsAtEntry = -1
        var rowsAtExit = -1
        var eventsAtExit = -1
        val txRepository = newRepository(
            transactions = object : WriteTransactionRunner {
                override suspend fun <R> run(block: suspend () -> R): R {
                    runs++
                    rowsAtEntry = entryRowCount()
                    return block().also {
                        rowsAtExit = entryRowCount()
                        eventsAtExit = events.size
                    }
                }
            },
        )
        backgroundScope.launch { txRepository.bookShelfEvents.toList(events) }
        runCurrent() // SharedFlow 无 replay，先让订阅者就位

        txRepository.addToShelf(
            BookShelfEntity(noteUrl = "http://book").apply {
                bookInfo = BookInfoEntity(name = "斗破苍穹")
                chapterList = listOf(
                    ChapterListEntity(contentRef = "http://a/1", durChapterIndex = 0),
                    ChapterListEntity(contentRef = "http://a/2", durChapterIndex = 1),
                )
            }
        )
        runCurrent()

        assertEquals("整个条目只该提交一次写事务", 1, runs)
        assertEquals("事务开始时库内不得有半截条目可被读到", 0, rowsAtEntry)
        // 1 book_info + 1 book_shelf + 2 chapter_list + 1 book_group
        assertEquals("事务返回时整个条目已就位", 5, rowsAtExit)
        assertEquals("未提交的写不是事实：事务内不该已经广播 Added", 0, eventsAtExit)
        assertTrue("提交后才发事件", events.any { it is BookShelfEvent.Added })
    }

    @Test
    fun `旧 TXT 仅含 BOM 的首章显示书名，缺失的首章仍返回空`() = runTest {
        val location = seedLocalBook("legacy", 0 to "第一章", 1 to "第一章")
        val book = checkNotNull(repository.getBookWithDetails("legacy"))
        check(store.chapterFile(location, 0).delete())
        assertNull(repository.loadChapter(book, 0, "第一章"))

        store.writeChapter(location, 0, listOf("\uFEFF"))
        assertEquals("样书", repository.loadChapter(book, 0, "第一章")?.displayText?.trim())
        assertEquals(listOf("\uFEFF"), store.readParagraphs(location, 0))
    }

    @Test
    fun `同位置换了章节后阅读内存缓存不返回旧章`() = runTest {
        val book = BookShelfEntity(noteUrl = "book", tag = "source")
        repository.loadChapter(book, 1, "原第二章", "chapter-2")
        val current = repository.loadChapter(book, 1, "新第二章", "chapter-1")
        assertEquals("新第二章", current?.title)
    }

    @Test
    fun `removeFromShelf 级联清理章节与关联记录`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "待删除")
            chapterList = listOf(
                ChapterListEntity(contentRef = "http://a/1"),
                ChapterListEntity(contentRef = "http://a/2"),
            )
        }
        val stored = repository.addToShelf(shelf)

        repository.removeFromShelf(stored)

        assertNull(daos.shelf.getBookByUrl("http://book"))
        assertNull(daos.info.getBookInfoByUrl("http://book"))
        assertTrue(daos.chapter.getChaptersForBook("http://book").isEmpty())
        // M2：book_group 行随书删除
        assertTrue(daos.group.storedValues().isEmpty())
    }

    // ===== 事件总线（ADR-0004：SharedFlow 替代 RxBus） =====

    @Test
    fun `addToShelf 发射 Added 事件`() : Unit = runTest {
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent() // 先让订阅者完成订阅（SharedFlow 无 replay，晚订阅会丢事件）

        repository.addToShelf(BookShelfEntity(noteUrl = "http://book", bookInfo = BookInfoEntity(name = "书")))
        runCurrent()

        assertTrue(events.any { it is BookShelfEvent.Added })
    }

    @Test
    fun `removeFromShelf 发射 Removed 事件`() : Unit = runTest {
        val shelf = repository.addToShelf(BookShelfEntity(noteUrl = "http://book", bookInfo = BookInfoEntity(name = "书")))

        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent()

        repository.removeFromShelf(shelf)
        runCurrent()

        assertTrue(events.any { it is BookShelfEvent.Removed })
    }

    @Test
    fun `saveProgress 刷新最后阅读时间并发射 ProgressUpdated 事件`() : Unit = runTest {
        val shelf = repository.addToShelf(BookShelfEntity(noteUrl = "http://book", bookInfo = BookInfoEntity(name = "书")))

        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent()

        repository.saveProgress(shelf)
        runCurrent()

        val saved = events.filterIsInstance<BookShelfEvent.ProgressUpdated>().single().bookShelf
        assertTrue(saved.finalDate > 0L)
        assertEquals(saved.finalDate, daos.shelf.getBookByUrl("http://book")?.finalDate)
        assertEquals(0L, shelf.finalDate)
    }

    /**
     * 书架行在、`chapter_list` 为零时不钳：零行没有「最后一行」，钳成 0 会把
     * 「加书架时目录没抓到、之后靠追更补齐」的进度抹回第一章。这类行仍可更新进度，
     * 等章节补齐后再按行数钳。
     */
    @Test
    fun `saveProgress 在书架行存在但章节为零时保留原进度`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://no-chapters", durChapter = 42)
        daos.shelf.insert(shelf)

        repository.saveProgress(shelf)

        assertEquals(
            "零章时没有可钳的上界，进度必须原样保留",
            42,
            daos.shelf.getBookByUrl(shelf.noteUrl)?.durChapter,
        )
    }

    @Test
    fun `saveProgress 在 book_shelf 没有对应行时不写半行`() : Unit = runTest {
        val notOnShelf = BookShelfEntity(noteUrl = "http://not-on-shelf", durChapter = 3)
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent()

        repository.saveProgress(notOnShelf)
        runCurrent()

        assertNull(
            "未加书架先读不进库：半行会被当成在架证据，随后只剩孤儿章节",
            daos.shelf.getBookByUrl(notOnShelf.noteUrl),
        )
        assertTrue(
            "没有落库就不该发 ProgressUpdated",
            events.none { it is BookShelfEvent.ProgressUpdated },
        )
    }

    /**
     * 「先查后写」之间仍可能被并发移出书架：写回必须用 `UPDATE`（主键不匹配即 no-op），
     * 不能是 REPLACE——后者会把刚删掉的行重新插一条「有 `book_shelf`、无 `book_info`」的半行。
     * 这里让假 DAO 在存在性检查那一刻删行，锁住写回操作本身不会 upsert。
     */
    @Test
    fun `saveProgress 在检查后行被删时不重建半行`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://deleted-after-check", durChapter = 3)
        daos.shelf.insert(shelf)
        val deletingShelfDao = object : BookShelfDao by daos.shelf {
            override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity? {
                val row = daos.shelf.getBookByUrl(noteUrl)
                // 模拟检查与写回之间的并发移出：本次调用拿到的快照仍然有效
                daos.shelf.deleteByUrl(noteUrl)
                return row
            }
        }
        val racingRepository = newRepository(deletingShelfDao)
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { racingRepository.bookShelfEvents.toList(events) }
        runCurrent()

        racingRepository.saveProgress(shelf)
        runCurrent()

        assertNull(
            "写回必须是不存在的行就 no-op；REPLACE 会把它重新插成半行",
            daos.shelf.getBookByUrl(shelf.noteUrl),
        )
        assertTrue(
            "行已不在，update 返回 0，不能再声称进度更新成功",
            events.none { it is BookShelfEvent.ProgressUpdated },
        )
    }

    // ===== 关联查询与孤立记录清理 =====

    @Test
    fun `书架过滤孤立记录 单本目录按序号读取`() : Unit = runTest {
        val okShelf = BookShelfEntity(noteUrl = "http://ok")
        val orphanShelf = BookShelfEntity(noteUrl = "http://orphan")
        // 正常书：章节故意乱序（rowid 错序回归），验证按 durChapterIndex 显式排序
        daos.shelf.fullInfoSeed.add(
            BookShelfFullInfo(
                bookShelf = okShelf,
                info = BookInfoEntity(noteUrl = "http://ok", name = "正常书"),
                chapters = listOf(
                    ChapterListEntity(noteUrl = "http://ok", contentRef = "c2", durChapterIndex = 2),
                    ChapterListEntity(noteUrl = "http://ok", contentRef = "c0", durChapterIndex = 0),
                    ChapterListEntity(noteUrl = "http://ok", contentRef = "c1", durChapterIndex = 1),
                ),
            )
        )
        // 孤立书：info 为 null，应被过滤并触发 deleteByUrl 清理
        daos.shelf.fullInfoSeed.add(BookShelfFullInfo(bookShelf = orphanShelf, info = null, chapters = emptyList()))

        val result = repository.getShelfSummaries()

        assertEquals(1, result.size)
        assertEquals("http://ok", result[0].noteUrl)
        assertEquals(listOf("c0", "c1", "c2"), repository.getBookWithDetails(result.single().noteUrl)?.chapterList?.map { it.contentRef })
        assertTrue(orphanShelf.noteUrl in daos.shelf.deletedUrls)
    }

    /**
     * 孤立条目的清理必须删四表，而不是只删 `book_shelf`。
     *
     * 库里没有外键级联；只删书架行会把 `chapter_list`/`book_info`/`book_group`
     * 留成永久孤儿（`BookRepository` 的换源 KDoc 已承认反向孤儿没有清理路径）。
     * 这个用例同时守住「半行进库后的回收」和「历史遗留孤立数据」两个来源。
     */
    @Test
    fun `getShelfSummaries 清理孤立条目时连章节与关联行一起删`() : Unit = runTest {
        val orphan = BookShelfEntity(noteUrl = "http://orphan-all-tables")
        daos.shelf.fullInfoSeed.add(BookShelfFullInfo(bookShelf = orphan, info = null, chapters = emptyList()))
        daos.chapter.insertAll(
            listOf(ChapterListEntity(noteUrl = orphan.noteUrl, contentRef = "orphan-c1", durChapterIndex = 0))
        )
        daos.group.insert(
            BookGroupEntity(
                commentKey = CommentKey.compute("孤儿书", ""),
                noteUrl = orphan.noteUrl,
                isPrimary = true,
            )
        )

        repository.getShelfSummaries()

        assertTrue(
            "章节行必须随孤立条目一起清掉，否则永久躺在库里",
            daos.chapter.getChaptersForBook(orphan.noteUrl).isEmpty(),
        )
        assertTrue(
            "关联行同理",
            daos.group.getAllForNoteUrl(orphan.noteUrl).isEmpty(),
        )
        assertTrue(orphan.noteUrl in daos.shelf.deletedUrls)
    }

    /**
     * 对账的读面判它孤立之后、删除之前，加书架可能刚把 `book_info` 补齐：清理必须在事务内
     * 复核仍是孤立，否则会把刚落库的整条目连书带目录一起删掉。这里用「读面说孤立、库里已有
     * `book_info`」复现这个时间窗，不靠时序。
     */
    @Test
    fun `getShelfSummaries 不删刚补齐 book_info 的条目`() : Unit = runTest {
        val raced = BookShelfEntity(noteUrl = "http://raced-in")
        // 读面（fullInfoSeed）仍按孤立返回，但库里这一刻已经有了 book_info——竞态收口后的现场
        daos.shelf.fullInfoSeed.add(BookShelfFullInfo(bookShelf = raced, info = null, chapters = emptyList()))
        daos.info.insert(BookInfoEntity(noteUrl = raced.noteUrl, name = "斗破苍穹"))
        daos.chapter.insertAll(
            listOf(ChapterListEntity(noteUrl = raced.noteUrl, contentRef = "raced-c1", durChapterIndex = 0))
        )

        repository.getShelfSummaries()

        assertTrue(
            "book_info 已在的条目不是孤立条目，章节行不能被清掉",
            daos.chapter.getChaptersForBook(raced.noteUrl).isNotEmpty(),
        )
        assertTrue(
            "书架行同理，整条目要留在库里",
            raced.noteUrl !in daos.shelf.deletedUrls,
        )
    }

    @Test
    fun `observeBookShelf 过滤 info 为空的条目并填充 bookInfo`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://ok")
        daos.shelf.fullInfoSeed += listOf(
            BookShelfFullInfo(shelf, BookInfoEntity(noteUrl = "http://ok", name = "书名"), emptyList()),
            BookShelfFullInfo(BookShelfEntity(noteUrl = "http://orphan"), null, emptyList()),
        )

        val observed = mutableListOf<List<BookShelfEntity>>()
        backgroundScope.launch { repository.observeBookShelf().toList(observed) }
        runCurrent()

        val latest = observed.last()
        assertEquals(1, latest.size)
        assertEquals("书名", latest[0].bookInfo?.name)
    }

    // ===== M2：拆分/修键 =====

    @Test
    fun `覆盖移除旧书并保留全部评论关联和新书主键`() : Unit = runTest {
        val info = BookInfoEntity(name = "斗破苍穹", author = "天蚕土豆")
        val old = repository.addToShelf(BookShelfEntity(noteUrl = "old", bookInfo = info))
        val replacement = repository.addToShelf(BookShelfEntity(noteUrl = "new", bookInfo = info))
        val ownKey = CommentKey.compute("斗破苍穹", "天蚕土豆")
        val mergedKey = CommentKey.compute("斗破苍穹", "土豆")
        daos.group.insert(BookGroupEntity(mergedKey, "old", isPrimary = false))

        repository.removeFromShelf(old, ImportReplacement(replacement, ownKey))

        val newRows = daos.group.getAllForNoteUrl("new")
        assertEquals(setOf(ownKey, mergedKey), newRows.map { it.commentKey }.toSet())
        assertEquals(ownKey, newRows.single { it.isPrimary }.commentKey)
        assertTrue(newRows.single { it.commentKey == mergedKey }.isPrimary.not())
        assertNull(repository.getBookByUrl("old"))
        assertTrue(daos.group.getAllForNoteUrl("old").isEmpty())
    }

    @Test
    fun `阅读期间本地书完成补章，原条目在末章能回读新增目录且不查书源`() = runTest {
        seedLocalBook("old", 0 to "首章")
        val reading = requireNotNull(repository.getBookWithDetails("old"))
        seedLocalBook("new", 0 to "首章", 1 to "新增")
        assertEquals(ImportMergeResult.Merged(1), repository.mergeBooks())

        val grown = requireNotNull(repository.syncAndReadGrowth(reading))
        assertEquals(reading.entryId, grown.entryId)
        assertEquals(listOf("首章", "新增"), grown.chapterList.map { it.durChapterName })
        assertNull(repository.syncAndReadGrowth(grown))
        assertTrue(sources.parserForCalls.isEmpty())
    }

    @Test
    fun `mergeTailChapters 旧书是新书前缀时只补尾部多出的章`() : Unit = runTest {
        seedLocalBook("old", 0 to "第一章 起", 1 to "第二章 承")
        seedLocalBook("new", 0 to "第一章 起", 1 to "第二章 承", 2 to "第三章 转")

        val outcome = repository.mergeBooks()

        assertTrue("应判为补章成功: $outcome", outcome is ImportMergeResult.Merged)
        assertEquals(1, (outcome as ImportMergeResult.Merged).appendedChapters)
        assertEquals(
            listOf("第一章 起", "第二章 承", "第三章 转"),
            daos.chapter.getChaptersForBook("old").map { it.durChapterName }
        )
        assertNull("新条目整本退场", daos.shelf.getBookByUrl("new"))
        assertTrue(daos.chapter.getChaptersForBook("new").isEmpty())
    }

    @Test
    fun `mergeTailChapters 章名序列分叉时既不补章也不删新条目`() : Unit = runTest {
        // 阿拉伯数字 vs 汉字：normalize 不折叠数字形态，视为两套切分规则，宁可不补
        seedLocalBook("old", 0 to "第1章 起", 1 to "第2章 承")
        seedLocalBook("new", 0 to "第一章 起", 1 to "第二章 承", 2 to "第三章 转")

        val outcome = repository.mergeBooks()

        assertEquals(ImportMergeResult.Diverged, outcome)
        assertEquals(2, daos.chapter.getChaptersForBook("old").size)
        assertNotNull("新条目必须留着——放弃补章就等于两本共存", daos.shelf.getBookByUrl("new"))
    }

    @Test
    fun `mergeTailChapters 旧书索引有洞时接在末位之后不覆写既有章`() : Unit = runTest {
        seedLocalBook("old", 0 to "第一章", 1 to "第二章", 5 to "第六章")
        seedLocalBook("new", 0 to "第一章", 1 to "第二章", 5 to "第六章", 6 to "第七章")

        val outcome = repository.mergeBooks()

        assertTrue("$outcome", outcome is ImportMergeResult.Merged)
        val rows = daos.chapter.getChaptersForBook("old")
        assertEquals(listOf(0, 1, 5, 6), rows.map { it.durChapterIndex })
        assertEquals("索引不撞车，content_ref 也不该重复", rows.size, rows.map { it.contentRef }.toSet().size)
    }

    @Test
    fun `mergeTailChapters 目标是网络书时拒绝补章`() : Unit = runTest {
        daos.shelf.insert(BookShelfEntity(noteUrl = "old", tag = "书源A"))
        seedLocalBook("new", 0 to "第一章", 1 to "第二章")

        assertEquals(ImportMergeResult.TargetNotLocal, repository.mergeBooks())
        assertNotNull("拒绝补章不得顺带把新导入的那本删掉", daos.shelf.getBookByUrl("new"))
    }

    @Test
    fun `补章读到缺失或损坏的文件时保留两本书和原目录 允许重试补入合法空章`() = runTest {
        val old = seedLocalBook("old", 0 to "甲")
        val source = seedLocalBook("new", 0 to "甲", 1 to "乙", 2 to "丙")
        val last = store.chapterFile(source, 2)
        assertTrue(last.delete())
        for (attempt in 1..2) {
            val result = runCatching { repository.mergeBooks() }
            assertTrue("源文件异常却提交了补章", result.isFailure)
            assertEquals(1, daos.chapter.getChaptersForBook("old").size)
            assertEquals(3, daos.chapter.getChaptersForBook("new").size)
            assertFalse(store.hasChapter(old, 1))
            assertTrue(store.hasChapter(source, 1))
            last.writeBytes(byteArrayOf(0xff.toByte()))
        }
        last.writeText("")
        assertEquals(ImportMergeResult.Merged(2), repository.mergeBooks())
        assertEquals("乙", store.requireChapter(old, 1, ""))
        assertEquals("", store.requireChapter(old, 2, ""))
    }

    @Test
    fun `补章事务失败只撤回本次写入的正文 不覆盖已有不同内容`() = runTest {
        val old = seedLocalBook("old", 0 to "甲")
        val source = seedLocalBook("new", 0 to "甲", 1 to "乙", 2 to "丙")
        store.writeChapter(old, 2, listOf("另一版"))
        assertTrue(runCatching { repository.mergeBooks() }.isFailure)
        assertEquals("另一版", store.requireChapter(old, 2, ""))
        assertFalse(store.hasChapter(old, 1))

        store.writeChapter(old, 2, listOf("丙"))
        val failure = IOException("写事务失败")
        val failing = newRepository(transactions = object : WriteTransactionRunner {
            override suspend fun <R> run(block: suspend () -> R): R = throw failure
        })
        val error = runCatching { failing.mergeBooks() }.exceptionOrNull()
        assertEquals(failure.message, error?.message)
        assertFalse(store.hasChapter(old, 1))
        assertEquals("丙", store.requireChapter(old, 2, ""))
        assertEquals(3, daos.chapter.getChaptersForBook("new").size)
        assertTrue(store.hasChapter(source, 1))
    }

    @Test
    fun `重试补章保留已读过的来源及其进度`() = runTest {
        val old = seedLocalBook("old", 0 to "甲")
        val source = seedLocalBook("new", 0 to "甲", 1 to "乙")
        val entry = checkNotNull(repository.getBookByUrl("new"))
        repository.saveProgress(entry.copy(durChapterPage = 3))

        assertEquals(ImportMergeResult.Protected, repository.mergeBooks())
        assertEquals(3, repository.getBookByUrl("new")?.durChapterPage)
        assertTrue(store.hasChapter(source, 1))
        assertFalse(store.hasChapter(old, 1))
    }

    private suspend fun BookRepository.mergeBooks() = mergeTailChapters(
        source = checkNotNull(getBookByUrl("new")),
        target = checkNotNull(getBookByUrl("old")),
    )

    private suspend fun seedLocalBook(noteUrl: String, vararg chapters: Pair<Int, String>): BookLocation {
        val location = BookLocation(noteUrl, BookFormat.TXT, BookShelfEntity.LOCAL_TAG)
        repository.addToShelf(
            BookShelfEntity(
                noteUrl = noteUrl, tag = BookShelfEntity.LOCAL_TAG, bookFormat = BookFormat.TXT.name,
                bookInfo = BookInfoEntity(name = "样书"), originalSha256 = "摘要",
                chapterList = chapters.map { (index, name) ->
                    store.writeChapter(location, index, listOf(name))
                    ChapterListEntity(
                        durChapterIndex = index, contentRef = store.chapterRef(noteUrl, index), durChapterName = name,
                    )
                },
            )
        )
        return location
    }

    @Test
    fun `reconcileContentStore 按书架活书集合回收无主目录与 tmp 残留`() : Unit = runTest {
        val liveId = "a".repeat(32)
        val orphanId = "b".repeat(32)
        daos.shelf.insert(BookShelfEntity(noteUrl = liveId))
        assertTrue(File(booksRoot.root, liveId).mkdirs())
        assertTrue(File(booksRoot.root, orphanId).mkdirs())
        assertTrue(File(booksRoot.root, "$orphanId.tmp").mkdirs())

        repository.reconcileContentStore()

        assertTrue("书架上有的书目录必须留着", File(booksRoot.root, liveId).exists())
        assertFalse("DB 已无书的目录要回收", File(booksRoot.root, orphanId).exists())
        assertFalse("导入中断留下的 .tmp 暂存目录要回收", File(booksRoot.root, "$orphanId.tmp").exists())
    }

    @Test
    fun `splitBook removes specific key row without affecting others`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹")
        }
        repository.addToShelf(shelf)
        // 手动加一行 secondary
        val secondaryKey = CommentKey.compute("斗破苍穹", "未知作者")
        daos.group.insert(BookGroupEntity(secondaryKey, "http://book", isPrimary = false))

        repository.splitBook(repository.getBookMatch(shelf.noteUrl), secondaryKey)

        val rows = daos.group.getAllForNoteUrl("http://book")
        assertEquals(1, rows.size)
        assertEquals(CommentKey.compute("斗破苍穹", ""), rows[0].commentKey)
    }

    @Test
    fun `校准匹配信息后通知书架且旧阅读快照保存进度不回滚校准`(): Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹", author = "天蚕土豆")
        }
        val stale = repository.addToShelf(shelf).copy(durChapter = 2, durChapterPage = 3)
        val events = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { repository.bookShelfEvents.toList(events) }
        runCurrent()

        repository.updateMatchMeta(repository.getBookMatch(shelf.noteUrl), "《斗破苍穹》", "天蚕土豆")
        repository.updateMatchMeta(repository.getBookMatch(shelf.noteUrl), "斗破", "土豆")
        runCurrent()
        assertEquals(List(2) { BookShelfEvent.MatchMetaUpdated(shelf.noteUrl) }, events)

        repository.saveProgress(stale)
        val stored = requireNotNull(daos.shelf.getBookByUrl(shelf.noteUrl))
        assertEquals("斗破", stored.matchName)
        assertEquals("土豆", stored.matchAuthor)
        assertEquals(2, stored.durChapter)
        assertEquals(3, stored.durChapterPage)
        assertTrue(stored.finalDate > 0)
    }

    @Test
    fun `updateMatchMeta recalculates key and switches primary`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹", author = "天蚕土豆")
        }
        repository.addToShelf(shelf)
        val oldKey = CommentKey.compute("斗破苍穹", "天蚕土豆")

        repository.updateMatchMeta(repository.getBookMatch(shelf.noteUrl), "斗破苍穹", "土豆")

        val rows = daos.group.getAllForNoteUrl("http://book")
        // 旧键保留（降级为非主键），新键成为主键
        assertEquals(2, rows.size)
        val newPrimary = rows.single { it.isPrimary }
        assertEquals(CommentKey.compute("斗破苍穹", "土豆"), newPrimary.commentKey)
        assertTrue(rows.any { it.commentKey == oldKey && !it.isPrimary })
    }

    @Test
    fun `updateMatchMeta 把元数据与切主键收进同一次写事务`() : Unit = runTest {
        var runs = 0
        val txRepository = newRepository(transactions = ImmediateTransactionRunner { runs++ })
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹", author = "天蚕土豆")
        }
        txRepository.addToShelf(shelf)

        val match = txRepository.getBookMatch(shelf.noteUrl)
        val runsBeforeSwitchKey = runs
        txRepository.updateMatchMeta(match, "斗破苍穹", "土豆")

        // 键行写入 + matchName/matchAuthor 更新必须在同一个事务里：
        // 分开提交会留下「书名已改、主键仍是旧键」或「零行 primary」两种半截状态
        assertEquals(1, runs - runsBeforeSwitchKey)
    }

    @Test
    fun `updateMatchMeta 键等价时只落库元数据不动键行`() : Unit = runTest {
        val shelf = BookShelfEntity(noteUrl = "http://book").apply {
            bookInfo = BookInfoEntity(name = "斗破苍穹", author = "天蚕土豆")
        }
        repository.addToShelf(shelf)

        // 归一化会去掉书名号：《斗破苍穹》与 斗破苍穹 算出同一个键。键行不必动，
        // 但用户输入的写法必须落库——修键面板的回显来自这两列，不写回来「改了却显示旧值」
        // 看起来就像保存失败
        repository.updateMatchMeta(repository.getBookMatch(shelf.noteUrl), "《斗破苍穹》", "天蚕土豆")

        assertEquals("《斗破苍穹》", daos.shelf.getBookByUrl("http://book")?.matchName)
        assertEquals("天蚕土豆", daos.shelf.getBookByUrl("http://book")?.matchAuthor)
        val rows = daos.group.getAllForNoteUrl("http://book")
        assertEquals(1, rows.size)
        assertEquals(CommentKey.compute("斗破苍穹", "天蚕土豆"), rows.single().commentKey)
        assertTrue(rows.single().isPrimary)
    }
}

private class FakeChapterReader : ChapterReader {
    override suspend fun readChapter(entry: ChapterEntry, location: BookLocation): ChapterContent =
        ChapterContent(title = entry.title, paragraphs = listOf("fake content for ${entry.contentRef}"))
}
