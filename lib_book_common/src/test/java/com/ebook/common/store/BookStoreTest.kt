package com.ebook.common.store

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class BookStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var store: BookStore

    private val bookId = "3f9a1c7d5e6f7a8b9c0d1e2f3a4b5c6d"
    private val location = BookLocation(bookId, BookFormat.TXT, BookShelfEntity.LOCAL_TAG)

    @Before
    fun setUp() {
        root = tmp.newFolder("books")
        store = BookStore(root)
    }

    @Test
    fun `chapterRef 是自足的相对路径`() {
        val ref = store.chapterRef(bookId, 42)
        assertEquals("books/$bookId/c00042.txt", ref)
    }

    @Test
    fun `系统语言不改变新章路径 旧路径冲突时按目录中保存的引用读取`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("books/$bookId/c00012.txt", store.chapterRef(bookId, 12))
            val dir = store.bookDir(location).apply { mkdirs() }
            File(dir, "c٠٠٠١٢.txt").writeText("原版")
            File(dir, "c۰۰۰۱۳.txt").writeText("下一章")
            store.writeChapter(location, 12, listOf("另一版"))
            Locale.setDefault(Locale.US)
            assertEquals(listOf("原版"), store.readParagraphs(location, 12, "books/$bookId/c٠٠٠١٢.txt"))
            assertEquals(listOf("另一版"), store.readParagraphs(location, 12))
            assertEquals(listOf("下一章"), store.readParagraphs(location, 13))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `旧快照之后提交的书不会被对账当作孤儿删除`() = runTest {
        val snapshot = CompletableDeferred<Unit>()
        val imported = CompletableDeferred<Unit>()
        var live = emptySet<String>()
        val cleanup = launch {
            store.reconcile {
                val seen = live
                if (snapshot.complete(Unit)) imported.await()
                seen
            }
        }
        snapshot.await()
        store.changeLibrary {
            store.writeChapter(location, 0, listOf("正文"))
            live = setOf(bookId)
        }
        imported.complete(Unit)
        cleanup.join()
        assertEquals(listOf("正文"), store.readParagraphs(location, 0))
    }

    @Test
    fun `章文件往返无损且不掺入渲染层缩进`() {
        val paragraphs = listOf("第一段 保留空格", "第二段")
        store.writeChapter(location, 0, paragraphs)

        assertEquals(paragraphs, store.readParagraphs(location, 0))
        assertEquals("第一段 保留空格\n第二段", File(root, "$bookId/c00000.txt").readText())
    }

    @Test
    fun `后台重下和阅读器刷新失败都不影响并发离线阅读`() = runTest {
        val book = BookLocation("book", BookFormat.NETWORK, "source")
        store.loadNetworkChapter(book, 0, "ref", false) { listOf("离线正文") }
        for (background in listOf(true, false)) {
            val cache = ChapterContentCache()
            val gate = CompletableDeferred<Unit>()
            suspend fun read(force: Boolean): ChapterContent? {
                val text = store.loadNetworkChapter(book, 0, "ref", force) {
                    check(force)
                    gate.await()
                    if (background) throw java.io.IOException("断网")
                    emptyList()
                }
                return text.takeIf { it.isNotEmpty() }?.let { ChapterContent("章", it) }
            }
            val refresh = launch(start = CoroutineStart.UNDISPATCHED) {
                if (background) {
                    assertTrue(runCatching { read(true) }.exceptionOrNull() is java.io.IOException)
                } else {
                    assertEquals(null, cache.getOrLoad("ref", true) { read(true) })
                }
            }
            val reading = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad("ref") { read(false) } }
            gate.complete(Unit)
            refresh.join()
            assertEquals(listOf("离线正文"), reading.await()?.paragraphs)
        }
    }

    @Test
    fun `强刷和删书都能阻止旧网络请求迟到写回`() = runTest {
        val book = BookLocation("书", BookFormat.NETWORK, "源")
        val slow = CompletableDeferred<List<String>>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            store.loadNetworkChapter(book, 0, "first", false) { slow.await() }
        }
        store.loadNetworkChapter(book, 0, "first", true) { listOf("新") }
        slow.complete(listOf("旧"))
        old.await()
        assertEquals(listOf("新"), store.readParagraphs(book, 0, "first"))

        val loading = CompletableDeferred<List<String>>()
        val next = async(start = CoroutineStart.UNDISPATCHED) {
            store.loadNetworkChapter(book, 1, "second", false) { loading.await() }
        }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            store.loadNetworkChapter(book, 1, "second", false) { listOf("重试") }
        }
        store.deleteBook(book)
        next.cancel()
        waiting.join()
        assertFalse(store.hasChapter(book, 1, "second"))
        assertFalse(store.bookDir(book).exists())
    }

    @Test
    fun `整书缓存统计只认当前来源的非空正文，兼容旧章号但不串章`() = runTest {
        val book = BookLocation("https://book.test", BookFormat.NETWORK, "source")
        val chapters = listOf(1, 3, 4, 5, 6).map { ChapterAddress(it, "ref$it") }
        File(store.bookDir(book).apply { mkdirs() }, "c٠٠٠٠١.txt").writeText("旧版缓存")
        store.loadNetworkChapter(book, 3, "ref3", false) { listOf("正文") }
        store.loadNetworkChapter(book, 4, "other", false) { listOf("另一章") }
        store.loadNetworkChapter(book.copy(sourceUrl = "other"), 5, "ref5", false) { listOf("另一源") }
        store.chapterFile(book, 6, "ref6").createNewFile()

        assertEquals(setOf(1, 3), store.cachedChapterIndices(book, chapters.asSequence()))
        store.startNetworkEntry(book.bookId)
        assertEquals(setOf(3), store.cachedChapterIndices(book, chapters.asSequence()))
    }

    @Test
    fun `章文件缺失时 readParagraphs 返回空且 hasChapter 为假`() {
        assertEquals(emptyList<String>(), store.readParagraphs(location, 99))
        assertFalse(store.hasChapter(location, 99))
    }

    @Test
    fun `commitImport 把 tmp 暂存目录改名为正式目录`() {
        val staging = store.beginImport(bookId)
        assertTrue(staging.name.endsWith(".tmp"))
        store.writeChapterRaw(staging, 0, "内容")

        store.commitImport(staging, bookId)

        assertFalse(staging.exists())
        assertTrue(File(root, bookId).exists())
    }

    @Test
    fun `abortImport 删除暂存目录`() {
        val staging = store.beginImport(bookId)
        store.writeChapterRaw(staging, 0, "半本")

        store.abortImport(staging)

        assertFalse(staging.exists())
    }

    @Test
    fun `reconcile 只回收不在册目录与半成品残留不误删在册书`() = runTest {
        File(root, "$bookId/c00000.txt").apply { parentFile?.mkdirs(); writeText("在册") }
        File(root, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/c00000.txt").apply { parentFile?.mkdirs(); writeText("孤儿") }
        File(root, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb.txt").writeText("半成品")

        store.reconcile { setOf(bookId) }

        assertTrue(File(root, bookId).exists())
        assertFalse(File(root, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").exists())
        assertFalse(File(root, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb.txt").exists())
    }

    @Test
    fun `reconcile 不误删在册网络书的章缓存`() = runTest {
        // 网络书的 bookId 就是 noteUrl，含路径分隔符，落盘后是嵌套目录（真机形态
        // `books/https:/www.bqquge.com/30/c00000.txt`），而 reconcile 只拿 booksRoot 的
        // **第一层目录名**与在册 bookId 全串比对——首段（`www.bqquge.com`）永远不等于
        // noteUrl，于是整棵被当无主目录删掉，每次启动都把网络书的章缓存清空。
        // 这里刻意用不含冒号的 noteUrl：Windows 上 `https:` 不是合法目录名（mkdirs 静默
        // 失败、writeChapter 抛 FileNotFoundException），红的是主机差异而不是本缺陷。
        // 分隔符才是机制所在，真机形态由设备侧回路验。
        val noteUrl = "www.bqquge.com/30/"
        val network = BookLocation(noteUrl, BookFormat.NETWORK, noteUrl)
        store.writeChapter(network, 0, listOf("甲"))
        assertTrue("前置：网络书章文件已落盘", store.hasChapter(network, 0))

        store.reconcile { setOf(noteUrl) }

        assertTrue("在册网络书的章缓存不得被对账回收", store.hasChapter(network, 0))
    }

    @Test
    fun `含分隔符的 bookId 派生出单段目录名且不同 URL 不撞目录`() {
        val noteUrl = "www.bqquge.com/30/"

        val ref = store.chapterRef(noteUrl, 3)

        assertEquals("content_ref 必须仍是 books/<单段目录名>/<章文件> 三段", 3, ref.split('/').size)
        assertTrue(ref.startsWith("${BookStore.DIR_NAME}/"))
        assertTrue(ref.endsWith("/c00003.txt"))
        assertFalse("URL 不得原样进目录名", ref.contains("bqquge"))
        // 换成「替换非法字符」的实现会让这两条撞成同一个目录 = 串书，md5 不会
        assertNotEquals(
            store.chapterRef("www.x.com/a/b/", 0),
            store.chapterRef("www.x.com/a_b/", 0),
        )
    }

    @Test
    fun `storageUsage 每本网络书各算一册`() {
        store.writeChapter(BookLocation("www.a.com/1/", BookFormat.NETWORK, "www.a.com/1/"), 0, listOf("甲"))
        store.writeChapter(BookLocation("www.a.com/2/", BookFormat.NETWORK, "www.a.com/2/"), 0, listOf("乙"))

        assertEquals("旧布局下两本网络书共用一个顶层目录，会被数成 1 册", 2, store.storageUsage().bookCount)
    }

    @Test
    fun `deleteBook 不牵连 URL 路径互为前缀的另一本网络书`() {
        val short = BookLocation("www.a.com/book/", BookFormat.NETWORK, "www.a.com/book/")
        val nested = BookLocation("www.a.com/book/30/", BookFormat.NETWORK, "www.a.com/book/30/")
        store.writeChapter(short, 0, listOf("甲"))
        store.writeChapter(nested, 0, listOf("乙"))

        store.deleteBook(nested)

        assertFalse(store.hasChapter(nested, 0))
        assertTrue("删一本书不得连带删掉 URL 前缀相同的另一本", store.hasChapter(short, 0))
    }

    @Test
    fun `deleteBook 删除整本书目录`() {
        store.writeChapter(location, 0, listOf("甲"))
        store.writeChapter(location, 1, listOf("乙"))

        store.deleteBook(location)

        assertFalse(File(root, bookId).exists())
    }

    @Test
    fun `storageUsage 一次遍历同时给出字节与册数`() {
        File(root, "$bookId/c00000.txt").apply { parentFile?.mkdirs(); writeText("甲") }
        File(root, "cccccccccccccccccccccccccccccccc/c00000.txt").apply { parentFile?.mkdirs(); writeText("乙") }
        File(root, "dddddddddddddddddddddddddddddddd.tmp").apply { parentFile?.mkdirs(); writeText("导入中") }
        File(root, "stray.txt").writeText("散落文件")

        val usage = store.storageUsage()

        assertEquals("册数不含 .tmp 半成品与散落文件", 2, usage.bookCount)
        assertEquals("字节是全部章文件之和（含半成品与散落文件）",
            "甲".toByteArray().size + "乙".toByteArray().size + "导入中".toByteArray().size + "散落文件".toByteArray().size,
            usage.bytes.toInt())
    }

    @Test
    fun `空内容仓库的 storageUsage 两项都归零`() {
        val usage = store.storageUsage()

        assertEquals(0L, usage.bytes)
        assertEquals(0, usage.bookCount)
    }

    @Test
    fun `内容仓库目录不存在时 storageUsage 也不抛异常`() {
        val usage = BookStore(File(root, "not-created")).storageUsage()

        assertEquals(0L, usage.bytes)
        assertEquals(0, usage.bookCount)
    }
}
