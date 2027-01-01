package com.ebook.book.importer

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.TxtSourceReader
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.DirectTransactionRunner
import com.ebook.common.repository.FakeDaos
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

class LocalImportCoordinatorTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var booksRoot: File
    private lateinit var scratch: File
    private lateinit var store: BookStore
    private lateinit var daos: FakeDaos
    private lateinit var bookRepository: BookRepository
    private lateinit var importer: LocalBookImporter
    private lateinit var coordinator: LocalImportCoordinator

    @Before
    fun setUp() {
        booksRoot = tmp.newFolder("books")
        scratch = tmp.newFolder("scratch")
        store = BookStore(booksRoot)
        daos = FakeDaos()
        bookRepository = BookRepository(
            daos.shelf, daos.info, daos.chapter, daos.group, daos.download,
            chapterReaders = mapOf(BookFormat.TXT to TxtSourceReader(store)),
            // 导入路径不换源，空清单的假书源管理器只为补齐构造参数
            sourceResolver = FakeBookSourceManager(),
            bookStore = store,
            contentCache = ChapterContentCache(),
            transactions = DirectTransactionRunner,
        )
        importer = LocalBookImporter(
            bookStore = store,
            scratchDir = scratch,
            readers = mapOf(BookFormat.TXT to TxtSourceReader(store)),
            bookShelfDao = daos.shelf,
            bookShelfRepository = bookRepository,
        )
        coordinator = LocalImportCoordinator(importer, bookRepository)
    }

    private suspend fun restore(
        file: File,
        choose: suspend (ImportDuplicateState.Detected) -> DuplicateResolution = { error("不应询问处置") },
    ): RestoreOutcome {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString()
        return coordinator.restore(file, digest, choose)
    }

    @Test
    fun `确认覆盖时旧书已重新入架则保留新版本及正文`() = runTest {
        val old = book("第一章 起\n旧", name = "书名 作者：作者.txt")
        val newer = book("第一章 起\n新", name = "《书名》 作者：作者.txt")
        val original = importer.import(old).bookShelf
        val result = restore(newer) {
            bookRepository.removeFromShelf(original)
            importer.import(old)
            DuplicateResolution.OVERWRITE
        }
        assertEquals(RestoreOutcome.Imported, result)
        assertEquals(2, daos.shelf.storedValues().size)
        val readded = checkNotNull(bookRepository.getBookWithDetails(original.noteUrl))
        val chapter = readded.chapterList.first()
        val body = bookRepository.loadChapter(
            readded, chapter.durChapterIndex, chapter.durChapterName, chapter.contentRef,
        )
        assertTrue(body?.paragraphs?.contains("旧") == true)
    }

    @Test
    fun `等待覆盖时旧书已校准到其他作品则保留其正文和评论关联`() = runTest {
        val old = importer.import(book("第一章 起\n旧", "书名 作者：作者.txt")).bookShelf
        val previous = bookRepository.getBookMatch(old.noteUrl)
        restore(book("第一章 起\n新", "《书名》 作者：作者.txt")) {
            bookRepository.updateMatchMeta(previous, "另一部", "其他作者")
            DuplicateResolution.OVERWRITE
        }
        assertEquals(2, daos.shelf.storedValues().size)
        assertEquals(setOf(previous.primaryKey), bookRepository.getBookMatch(old.noteUrl).associatedKeys)
        assertTrue(File(booksRoot, "${old.noteUrl}/c00000.txt").readText().contains("旧"))
    }

    @Test
    fun `恢复期间外部文件被改写仍只导入已核验的原件`() = runTest {
        val old = importer.import(book("第一章 起\n旧", "书名 作者：作者.txt")).bookShelf
        val newer = book("第一章 起\n新", "《书名》 作者：作者.txt")
        assertEquals(RestoreOutcome.Imported, restore(newer) {
            newer.writeText("第一章 起\n文件已被替换")
            DuplicateResolution.KEEP_BOTH
        })
        val added = daos.shelf.storedValues().single { it.noteUrl != old.noteUrl }
        assertTrue(File(booksRoot, "${added.noteUrl}/c00000.txt").readText().contains("新"))
    }

    @Test
    fun `恢复和本地批次互斥，批次回调不能处置服务器原件`() = runTest {
        val old = book("第一章 起\n旧", name = "书名 作者：作者.txt")
        val newer = book("第一章 起\n新", name = "《书名》 作者：作者.txt")
        assertEquals(RestoreOutcome.Imported, restore(old))

        val started = CompletableDeferred<ImportDuplicateState.Detected>()
        val choice = CompletableDeferred<DuplicateResolution>()
        val pending = async {
            restore(newer) { prompt ->
                started.complete(prompt)
                choice.await()
            }
        }
        val remote = awaitRealtime { started.await() }
        assertEquals(ImportDuplicateState.Idle, coordinator.duplicateState.value)
        assertEquals(RestoreOutcome.Busy, restore(old))
        coordinator.resolve(remote, DuplicateResolution.OVERWRITE)
        runCurrent()
        assertTrue(pending.isActive)
        assertEquals(1, daos.shelf.storedValues().size)
        choice.complete(DuplicateResolution.CANCEL)
        assertEquals(RestoreOutcome.Skipped, pending.await())
        assertEquals(1, daos.shelf.storedValues().size)

        assertEquals(RestoreOutcome.Imported, restore(newer) { DuplicateResolution.KEEP_BOTH })
        assertEquals(2, daos.shelf.storedValues().size)
    }

    @Test
    fun `本地批次等待处置时下载完成不展示也不接管本地处置框`() = runTest {
        val old = book("第一章 起\n旧", name = "书名 作者：作者.txt")
        val newer = book("第一章 起\n新", name = "《书名》 作者：作者.txt")
        importer.import(old)
        coordinator.submit(listOf(newer))
        val local = awaitDecision()
        assertEquals(RestoreOutcome.Busy, restore(old))
        assertTrue(coordinator.duplicateState.value === local)
        coordinator.resolve(local, DuplicateResolution.CANCEL)
        awaitRealtime { coordinator.progress.first { !it.running } }
        assertEquals(1, daos.shelf.storedValues().size)
    }

    @Test
    fun `退出同步页取消判重等待后释放导入锁`() = runTest {
        val original = book("第一章 起\n正文", "书名 作者：作者.txt")
        val newer = book("第一章 起\n新", "《书名》 作者：作者.txt")
        restore(original)
        val started = CompletableDeferred<Unit>()
        val pending = async { restore(newer) { started.complete(Unit); kotlinx.coroutines.awaitCancellation() } }
        awaitRealtime { started.await() }
        pending.cancelAndJoin()
        assertEquals(ImportDuplicateState.Idle, coordinator.duplicateState.value)
        assertEquals(RestoreOutcome.Imported, restore(book("第一章 起\n新书", "另一本.txt")))
        assertEquals(2, daos.shelf.storedValues().size)
    }

    @Test
    fun `同一份原件已在架时保留阅读进度和其他同名书，补过章后也不能误报已恢复`() = runTest {
        val original = book("第一章 起\n旧", "书名 作者：作者.txt")
        val entry = importer.import(original).bookShelf
        importer.import(book("第一章 起\n其他", "《书名》 作者：作者.txt"))
        val reading = entry.copy(
            bookInfo = null, chapterList = emptyList(), matchName = "校准", durChapterPage = 7,
            progressRef = entry.chapterList.first().contentRef, progressOffset = 13,
        )
        daos.shelf.insert(reading)
        val chapter = File(booksRoot, "${entry.noteUrl}/c00000.txt")
        val text = chapter.readText()
        assertTrue(chapter.delete())
        assertEquals(RestoreOutcome.AlreadyPresent, restore(original))
        assertEquals(text, chapter.readText())
        assertEquals(reading, daos.shelf.getBookByUrl(entry.noteUrl))

        val composite = reading.copy(originalSha256 = null)
        daos.shelf.insert(composite)
        val extra = entry.chapterList.last().copy(contentRef = "extra", durChapterIndex = 8)
        daos.chapter.insertAll(listOf(extra))
        assertEquals(RestoreOutcome.OriginalConflict, restore(original))
        assertEquals(composite, daos.shelf.getBookByUrl(entry.noteUrl))
        assertTrue(extra in daos.chapter.getChaptersForBook(entry.noteUrl))
        assertEquals(2, daos.shelf.storedValues().size)
    }

    @Test
    fun `submit imports file end to end and publishes batch outcome`() : Unit = runTest {
        val outcome = CompletableDeferred<ImportBatchOutcome>()
        backgroundScope.launch {
            coordinator.batchFinished.take(1).collect { outcome.complete(it) }
        }
        runCurrent()

        coordinator.submit(listOf(book("第一章 起\n正文甲")))

        val result = awaitRealtime { outcome.await() }
        assertEquals(1, result.successCount)
        assertEquals(0, result.failCount)
        assertEquals("批次结束后解析中列表必须清空", emptyList<ParsingBook>(), coordinator.parsingBooks.value)
        assertEquals("书架行已落库", 1, daos.shelf.storedValues().size)
    }

    @Test
    fun `只与网络书重复时不提供补章 选择共存后才写入新书`() = runTest {
        val file = book("第一章 起\n正文甲", name = "样本书 作者：某作者.txt")
        val meta = importer.parseMetadata(file)
        daos.shelf.insert(BookShelfEntity(noteUrl = "existing", tag = "source"))
        daos.info.insert(BookInfoEntity(name = "样本书", noteUrl = "existing", author = "某作者"))
        daos.group.insert(BookGroupEntity(meta.commentKey, "existing", isPrimary = true))

        val outcome = backgroundScope.async { coordinator.batchFinished.first() }
        runCurrent()

        coordinator.submit(listOf(file))

        val hit = awaitDecision()
        assertTrue(DuplicateResolution.MERGE !in hit.available)
        assertEquals(meta.title, hit.meta.title)
        assertEquals("处置前不得写新行（只有播种的那条）", 1, daos.shelf.storedValues().size)

        coordinator.resolve(hit, DuplicateResolution.KEEP_BOTH)
        val result = awaitRealtime { outcome.await() }
        assertEquals(1, result.successCount)
        assertEquals("同键共存：书架上两条", 2, daos.shelf.storedValues().size)
        assertTrue(coordinator.parsingBooks.value.isEmpty())
    }

    @Test
    fun `明确选择合并时可重试上次已成功入架的来源`() = runTest {
        val old = importer.import(book("第一章 起\n甲", "样书 作者：作者.txt")).bookShelf
        val source = book("第一章 起\n甲\n\n第二章 承\n乙", "《样书》作者：作者.txt")
        val incoming = importer.import(source).bookShelf
        val notice = CompletableDeferred<ImportNotice>()
        backgroundScope.launch { notice.complete(coordinator.notices.first()) }
        runCurrent()
        coordinator.submit(listOf(source))
        val prompt = awaitDecision()
        assertTrue(DuplicateResolution.MERGE in prompt.available)
        coordinator.resolve(prompt, DuplicateResolution.MERGE)
        assertEquals(ImportNotice.MergeAppended(1), awaitRealtime { notice.await() })
        assertEquals(2, daos.chapter.countForBook(old.noteUrl))
        assertEquals(null, daos.shelf.getBookByUrl(incoming.noteUrl))
    }

    @Test
    fun `上一条重复确认不能覆盖下一条 取消后只保留旧书`() = runTest {
        val old = importer.import(book("第一章 起\n旧", "样书 作者：作者.txt")).bookShelf
        val file = book("第一章 起\n新", "《样书》作者：作者.txt")
        val outcome = backgroundScope.async { coordinator.batchFinished.first() }
        runCurrent()
        coordinator.submit(listOf(file, file))

        val first = awaitDecision()
        val decideFirst: (DuplicateResolution) -> Unit = { coordinator.resolve(first, it) }
        decideFirst(DuplicateResolution.CANCEL)
        val second = awaitDecision(first)
        decideFirst(DuplicateResolution.OVERWRITE)
        coordinator.resolve(second, DuplicateResolution.CANCEL)

        assertEquals(ImportBatchOutcome(0, 0), awaitRealtime { outcome.await() })
        assertEquals(old.entryId, daos.shelf.storedValues().single().entryId)
        assertTrue(coordinator.parsingBooks.value.isEmpty())
    }

    private suspend fun awaitDecision(previous: ImportDuplicateState.Detected? = null) = awaitRealtime {
        coordinator.duplicateState.first { it is ImportDuplicateState.Detected && it !== previous }
            as ImportDuplicateState.Detected
    }

    private suspend fun <T> awaitRealtime(seconds: Int = 10, block: suspend () -> T): T =
        withContext(Dispatchers.Default) {
            withTimeout(seconds.seconds) { block() }
        }

    private fun book(content: String, name: String = "样本书.txt"): File =
        File(scratch, name).apply { writeText(content, Charsets.UTF_8) }
}
