package com.ebook.book.importer

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.BookSourceFile
import com.ebook.common.analyze.local.SourceReader
import com.ebook.common.analyze.local.TxtSourceReader
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.domain.CommentKey
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.FakeDaos
import com.ebook.common.repository.ImmediateTransactionRunner
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest

class LocalBookImporterTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var booksRoot: File
    private lateinit var scratch: File
    private lateinit var store: BookStore
    private lateinit var daos: FakeDaos
    private lateinit var importer: LocalBookImporter
    private var txCount = 0

    @Before
    fun setUp() {
        booksRoot = tmp.newFolder("books")
        scratch = tmp.newFolder("scratch")
        store = BookStore(booksRoot)
        daos = FakeDaos()
        importer = importerWith(TxtSourceReader(store))
    }

    private fun importerWith(reader: SourceReader): LocalBookImporter = LocalBookImporter(
        bookStore = store,
        scratchDir = scratch,
        readers = mapOf(BookFormat.TXT to reader),
        bookShelfDao = daos.shelf,
        bookShelfRepository = BookRepository(
            daos.shelf, daos.info, daos.chapter, daos.group, daos.download,
            chapterReaders = mapOf(BookFormat.TXT to reader),
            // 导入路径不换源，空清单的假书源管理器只为补齐构造参数
            sourceResolver = FakeBookSourceManager(),
            bookStore = store,
            contentCache = ChapterContentCache(),
            // 导入的四表写入由 ShelfEntryStore 走仓库注入的 runner；计数点因此跟着仓库走
            transactions = ImmediateTransactionRunner { txCount++ },
        ),
    )

    @Test
    fun `完整导入一次提交，原件摘要与可读章节一致且不留暂存文件`() = runTest {
        val source = book("第一章 起\n正文甲\n\n第二章 承\n正文乙")
        val result = importer.import(source)
        val shelf = result.bookShelf
        val location = BookLocation(shelf.noteUrl, BookFormat.TXT, shelf.tag)

        assertTrue(result.added)
        assertEquals(1, txCount)
        val digest = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).toHexString()
        assertEquals(digest, daos.shelf.getBookByUrl(shelf.noteUrl)?.originalSha256)
        val content = daos.chapter.getChaptersForBook(shelf.noteUrl).map {
            store.requireChapter(location, it.durChapterIndex, it.contentRef)
        }
        assertEquals(listOf("正文甲", "正文乙"), content)
        assertEquals(listOf(source), scratch.listFiles()?.toList())
        assertEquals(listOf(store.bookDir(location)), booksRoot.listFiles()?.toList())
    }

    @Test
    fun `旧条目验证同一份原件后只补摘要并保留原章页`() = runTest {
        val file = book("第一章 起\n正文甲\n\n第二章 承\n正文乙")
        val book = importer.import(file).bookShelf
        val legacy = book.copy(bookInfo = null, chapterList = emptyList(), originalSha256 = null, durChapter = 1, durChapterPage = 9)
        daos.shelf.insert(legacy)
        assertFalse(importer.verifyOriginal(file, "0".repeat(64)))
        assertEquals(legacy, daos.shelf.getBookByUrl(book.noteUrl))
        assertTrue(importer.verifyOriginal(file, requireNotNull(book.originalSha256)))
        assertEquals(legacy.copy(originalSha256 = book.originalSha256), daos.shelf.getBookByUrl(book.noteUrl))
    }

    @Test
    fun `切章内容不同或补过章时不能冒认原件且不改动本机正文`() = runTest {
        val file = book("第一章 起\n正文甲\n\n第二章 承\n正文乙")
        val entry = importer.import(file).bookShelf
        val digest = requireNotNull(entry.originalSha256)
        val legacy = entry.copy(bookInfo = null, chapterList = emptyList(), originalSha256 = null)
        daos.shelf.insert(legacy)
        val first = File(File(booksRoot, entry.noteUrl), "c00000.txt")
        val original = first.readBytes()
        first.writeText("不同的正文")
        assertFalse(importer.verifyOriginal(file, digest))
        assertEquals("不同的正文", first.readText())
        first.writeBytes(original)
        val extra = entry.chapterList.last().copy(contentRef = "extra", durChapterIndex = 8)
        daos.chapter.insertAll(listOf(extra))
        assertFalse(importer.verifyOriginal(file, digest))
        assertEquals(legacy, daos.shelf.getBookByUrl(entry.noteUrl))
    }

    @Test
    fun `含 BOM 的旧书仍按旧目录验证和补章`() = runTest {
        val source = book("\uFEFF第一章 起\n正文")
        val book = importer.import(source).bookShelf
        val location = BookLocation(book.noteUrl, BookFormat.TXT, book.tag)
        val digest = requireNotNull(book.originalSha256)
        // 旧版把首个标题前的 BOM 单独写成第 0 章。
        val first = book.chapterList.single()
        val second = first.copy(durChapterIndex = 1, contentRef = store.chapterRef(book.noteUrl, 1))
        daos.chapter.insertAll(listOf(second))
        store.writeChapter(location, 0, listOf("\uFEFF"))
        assertTrue(importer.verifyOriginal(source, digest))
        assertEquals("正文", store.requireChapter(location, 1, second.contentRef))
        assertEquals("\uFEFF", store.requireChapter(location, 0, first.contentRef))
        assertTrue(importer.verifyOriginal(source, digest))
    }

    @Test
    fun `同一份原件只能补回缺失文件 其他章节有冲突时不动两边`() = runTest {
        val source = book("第一章 起\n正文甲\n\n第二章 承\n正文乙")
        val entry = importer.import(source).bookShelf
        val location = BookLocation(entry.noteUrl, BookFormat.TXT, entry.tag)
        val first = store.chapterFile(location, 0)
        val second = store.chapterFile(location, 1)
        val before = first.readText()
        val expected = second.readText()
        assertTrue(second.delete())
        first.writeText("另一版")
        assertTrue(runCatching { importer.import(source) }.isFailure)
        assertEquals("另一版", first.readText())
        assertFalse(second.exists())
        first.writeText(before)
        assertEquals(entry, importer.import(source).bookShelf)
        assertEquals(expected, second.readText())
    }

    @Test
    fun `reimporting same file short-circuits without reparse`() = runTest {
        val source = book("第一章 起\n正文甲")
        val first = importer.import(source)

        txCount = 0
        val second = importer.import(source)

        assertFalse("重复导入不该再开事务", second.added)
        assertEquals(first.bookShelf.noteUrl, second.bookShelf.noteUrl)
        assertEquals(0, txCount)
    }

    @Test
    fun `只读一次的外部流保留书名和作者，关闭后无暂存副本`() = runTest {
        val stream = object : java.io.ByteArrayInputStream("第一章 起\n正文甲".toByteArray()) {
            var closed = false
            override fun close() {
                closed = true
                super.close()
            }
        }
        val result = importer.import("《星辰变》作者：我吃西红柿.TXT") { stream }
        val info = requireNotNull(result.bookShelf.bookInfo)
        assertEquals("星辰变", info.name)
        assertEquals("我吃西红柿", info.author)
        assertEquals(BookFormat.TXT.name, result.bookShelf.bookFormat)
        assertTrue(stream.closed)
        assertEmptyDir(scratch)
    }

    @Test
    fun `网络书标记不可作为扩展名导入 文件内容不被打开`() = runTest {
        var opened = false
        val failure = runCatching {
            importer.import("书.network") {
                opened = true
                "第一章\n正文".byteInputStream()
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("network"))
        assertFalse(opened)
        assertEmptyDir(scratch)
    }

    @Test
    fun `parseMetadata falls back to the display placeholder when author is unresolvable`() = runTest {
        val source = book("第一章 起\n正文甲", name = "只是本书名.txt")

        assertEquals("侠名", importer.parseMetadata(source).author)
    }

    @Test
    fun `book group row is written with derived comment key`() = runTest {
        val source = book("第一章 起\n正文甲", name = "剑来 作者：烽火戏诸侯.txt")

        val shelf = importer.import(source).bookShelf
        val row = daos.group.storedValues().single()

        assertEquals(shelf.noteUrl, row.noteUrl)
        assertTrue(row.isPrimary)
        assertEquals(
            CommentKey.compute("剑来", "烽火戏诸侯"),
            row.commentKey,
        )
    }

    @Test
    fun `提取封面时失败也要清除暂存目录和临时源文件`() = runTest {
        var coverAttempted = false
        val reader = object : SourceReader by TxtSourceReader(store) {
            override fun extractCover(source: BookSourceFile, targetDir: File) {
                File(targetDir, "cover.jpg").writeText("partial")
                coverAttempted = true
                throw IOException("读取封面失败")
            }
        }
        val file = book("第一章\n甲")
        val error = runCatching { importerWith(reader).import(file) }.exceptionOrNull()
        assertTrue("应在封面提取步骤失败，实际为 $error", coverAttempted && error is IOException)
        assertEquals("读取封面失败", error?.message)
        assertEmptyDir(booksRoot)
        assertEquals(listOf(file), scratch.listFiles()?.toList())
        assertTrue(daos.shelf.storedValues().isEmpty())
    }

    @Test
    fun `正文后段出现损坏字节时拒绝整本导入 并清理章节与临时原件`() = runTest {
        val source = book("\uFEFF第一章 起\n甲\n第二章 承\n" + "正文\n".repeat(100_000))
        source.appendBytes(byteArrayOf(0xFF.toByte()))

        val failure = runCatching { importer.import(source) }.exceptionOrNull()

        assertTrue("应在读取正文时解码失败，实际为 $failure", failure is CharacterCodingException)
        assertEmptyDir(booksRoot)
        assertEquals(listOf(source), scratch.listFiles()?.toList())
        assertTrue(daos.shelf.storedValues().isEmpty())
        assertTrue(daos.chapter.storedValues().isEmpty())
    }

    private fun book(content: String, name: String = "样本书.txt"): File =
        File(scratch, name).apply { writeText(content, Charsets.UTF_8) }

    private fun assertEmptyDir(dir: File) {
        assertEquals("$dir 应为空", 0, dir.list()?.size ?: 0)
    }
}
