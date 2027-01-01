package com.ebook.common.analyze.source

import com.ebook.api.entity.BookSourceRule
import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.store.BookStore
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.WebChapterEntity
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException
import com.ebook.source.analyze.JsoupBookParser
import com.ebook.source.analyze.BookContentParser
import com.ebook.source.script.JsEvaluationPendingException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsoupSourceReaderTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private lateinit var store: BookStore

    /** 脚本分支用例的归属 URL：[FakeBookSourceManager] 按 URL 键控 parser，脚本行也走同一张表 */
    private val SCRIPT_SOURCE_URL = "https://script.example.com"

    @Before
    fun setUp() {
        store = BookStore(tmpDir.root)
    }

    private fun readerWith(manager: SourceResolver) =
        JsoupSourceReader(store, manager)

    private fun rule(sourceUrl: String) = BookSourceRule(name = "源<$sourceUrl>", url = sourceUrl)

    @Test
    fun `同一章序号更换定位符或书源时不会误读旧正文`() = runTest {
        val location = scriptLocation()
        val old = ChapterEntry(1, "原第二章", "https://example.test/c2")
        val next = old.copy(contentRef = "https://example.test/c1")
        readerWithParser(FakeBookContentParser("乙")).readChapter(old, location)
        val content = readerWithParser(FakeBookContentParser("甲")).readChapter(next, location)
        assertEquals(listOf("甲"), content.paragraphs)

        val other = location.copy(sourceUrl = "https://other.example")
        val parser = FakeBookContentParser("另一个版本")
        val reader = readerWith(FakeBookSourceManager(mapOf(other.sourceUrl to parser)))
        assertEquals(listOf("另一个版本"), reader.readChapter(next, other).paragraphs)
        assertEquals(listOf("乙"), reader.readChapter(old, location).paragraphs)
    }

    @Test
    fun `普通取章遇到仅有 BOM 或非法 UTF8 的旧文件会修复并可离线重读`() = runTest {
        val location = scriptLocation()
        val online = readerWithParser(FakeBookContentParser("修复正文"))
        val offline = readerWith(FakeBookSourceManager())
        listOf("\uFEFF  ".toByteArray(), byteArrayOf(0xc3.toByte())).forEachIndexed { index, bytes ->
            val entry = ChapterEntry(index, "章节", "https://example.com/ch$index")
            val file = store.chapterFile(location, index, entry.contentRef)
            file.parentFile!!.mkdirs()
            file.writeBytes(bytes)
            assertEquals(listOf("修复正文"), online.readChapter(entry, location).paragraphs)
            assertEquals(listOf("修复正文"), offline.readChapter(entry, location).paragraphs)
        }
    }

    @Test
    fun `删源后仍能离线读 强刷返回空白时保留原副本`() = runTest {
        val location = scriptLocation()
        val entry = ChapterEntry(0, "第一章", "https://example.com/ch1")
        store.writeChapter(location, 0, listOf("原文"))
        val offline = readerWith(FakeBookSourceManager())
        assertEquals(listOf("原文"), offline.readChapter(entry, location).paragraphs)
        val refresh = entry.copy(forceRefresh = true)
        val empty = readerWithParser(FakeBookContentParser("\uFEFF   "))
        assertTrue(empty.readChapter(refresh, location).paragraphs.isEmpty())
        assertEquals(listOf("原文"), offline.readChapter(entry, location).paragraphs)

        val online = readerWithParser(FakeBookContentParser("新版"))
        online.readChapter(refresh, location)
        assertEquals(listOf("新版"), offline.readChapter(entry, location).paragraphs)
    }

    @Test
    fun `取正文用的是 location 归属那本书源的 parser，而不是全局默认源`(): Unit = runTest {
        val bound = rule("https://bound.example")
        val boundParser = JsoupBookParser(bound, OkHttpClient())
        val manager = FakeBookSourceManager(
            parsersBySourceUrl = mapOf(bound.url to boundParser)
        )
        val reader = readerWith(manager)

        val parser = reader.resolveParser(BookLocation("net-book", BookFormat.NETWORK, bound.url))

        assertSame("必须是这本书自己那源的 parser 实例", boundParser, parser)
        assertNotNull("原生行的 parser 必须能抓正文（BookContentParser）", parser as? BookContentParser)
        // 假件的 parser 表里只有这一条源，且本方法只被问过一次：解正文没有第二条取源路径
        // （全局默认源那个兜底出口已随同步读面一并删除，不再是可替代的解析入口）
        assertEquals("取源只该问一次，问的就是 location 里的归属", listOf(bound.url), manager.parserForCalls)
    }

    @Test
    fun `归属 URL 在库里查不到时抛 BookSourceNotFoundException 并带上该 URL`(): Unit = runTest {
        val manager = FakeBookSourceManager()
        val reader = readerWith(manager)

        val failure = runCatching {
            reader.resolveParser(BookLocation("net-book", BookFormat.NETWORK, "https://gone.example"))
        }.exceptionOrNull()
        if (failure !is BookSourceNotFoundException) {
            fail("书源被删后必须抛 BookSourceNotFoundException，不能退回默认源去抓，实际=$failure")
        }

        val typed = failure as BookSourceNotFoundException
        assertEquals("https://gone.example", typed.sourceUrl)
        assertEquals(listOf("https://gone.example"), manager.parserForCalls)
    }

    /**
     * 网络书的归属为空白 → [BookSourceNotFoundException]（脏数据，可由用户处置）。
     *
     * 旧断言把这一支与 `loc_book` 一起锁成「编程错误」的 [IllegalStateException]，那是错的：
     * 空白归属是数据问题（历史行 / 导入链漏传 tag），代码改不动它，上层只会把「不该发生的分支」
     * 吞成一行日志，于是 ADR-0016 承诺的「书源已失效」提示在阅读正文这条主路径上永远出不来。
     */
    @Test
    fun `空白归属抛 BookSourceNotFoundException（脏数据要能被用户看见）`(): Unit = runTest {
        val manager = FakeBookSourceManager()
        val reader = readerWith(manager)

        val failure = runCatching {
            reader.resolveParser(BookLocation("net-book", BookFormat.NETWORK, ""))
        }.exceptionOrNull()
        if (failure !is BookSourceNotFoundException) {
            fail("网络书没有书源归属必须报成可展示的书源异常，不能报成编程错误，实际=$failure")
        }

        val typed = failure as BookSourceNotFoundException
        assertTrue(
            "空白归属时消息要说得清是「没有书源信息」，不能是冒号后空无一物的「书源已失效：」，" +
                "实际=${typed.message}",
            typed.message.orEmpty().contains("这本书没有书源信息"),
        )
        assertTrue(
            "空白 URL 指不出是哪本书，消息必须带上 bookId 这个现场锚点，实际=${typed.message}",
            typed.message.orEmpty().contains("net-book"),
        )
        assertEquals("没有归属时压根不该去查库", emptyList<String>(), manager.parserForCalls)
    }

    /** 本地书被路由到网络 reader → 仍是「编程错误」，不能被报成书源已失效（本地书没有源可重导） */
    @Test
    fun `本地 tag 仍按编程错误报且不报成书源已失效`(): Unit = runTest {
        val manager = FakeBookSourceManager()
        val reader = readerWith(manager)

        val failure = runCatching {
            reader.resolveParser(
                BookLocation("local-book", BookFormat.NETWORK, BookShelfEntity.LOCAL_TAG)
            )
        }.exceptionOrNull()
        assertTrue(
            "本地书走到网络 reader 是路由 bug，应报 IllegalStateException 而不是书源已失效，实际=$failure",
            failure is IllegalStateException && failure !is BookSourceNotFoundException,
        )
        // 消息要能指出现场：哪个本地 tag 进来了、是哪本书，否则一行日志定位不了接线错在哪
        val message = failure?.message.orEmpty()
        assertTrue("消息应带本地 tag 值，实际=$message", message.contains(BookShelfEntity.LOCAL_TAG))
        assertTrue("消息应带 bookId，实际=$message", message.contains("local-book"))
        assertEquals("排除本地 tag 的判断不该落到查库", emptyList<String>(), manager.parserForCalls)
    }

    /**
     * 「取到的 parser 不支持抓正文」→ 编程错误。
     *
     * 2d 起这条判据不在 `resolveParser` 里（它只负责「按书找到源」，返回类型是 `BookParser`），
     * 而在 [JsoupSourceReader] 取文前的那次转型：`BookParser` 是发现面，只有实现
     * `BookContentParser` 的 parser 才有抓正文的能力，否则只能报编程错误。因此本例改走
     * `readChapter`，顺带锁住「这个分支不会被误报成书源已失效」。
     */
    @Test
    fun `取到的 parser 不支持抓正文时报编程错误而非书源失效`(): Unit = runTest {
        // 假 parser：resolveSource 命中了，但它只实现 BookParser、不实现 BookContentParser
        val manager = FakeBookSourceManager(
            parsersBySourceUrl = mapOf("https://other.example" to RecordingBookParser("https://other.example"))
        )
        val reader = readerWith(manager)

        val failure = runCatching {
            reader.readChapter(
                ChapterEntry(index = 0, title = "第一章", contentRef = "https://other.example/c1.html"),
                BookLocation("net-book", BookFormat.NETWORK, "https://other.example"),
            )
        }.exceptionOrNull()

        assertTrue("实际=$failure", failure is IllegalStateException && failure !is BookSourceNotFoundException)
        assertTrue(failure?.message.orEmpty().contains("https://other.example"))
    }

    /* ---------- 脚本分支（2d） ---------- */

    /** 脚本正文假件：实现 public 接缝 [BookContentParser] */
    private class FakeBookContentParser(
        private val text: String,
        private val error: Exception? = null,
    ) : BookParser, BookContentParser {
        val contentRefCalls = mutableListOf<String>()

        override suspend fun searchBook(content: String, page: Int): List<SearchBookEntity> = emptyList()
        override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity = bookShelf
        override suspend fun getChapterList(bookShelf: BookShelfEntity): WebChapterEntity<BookShelfEntity> =
            WebChapterEntity(data = bookShelf, next = false)
        override suspend fun getKindBook(url: String, page: Int): List<SearchBookEntity> = emptyList()
        override suspend fun fetchLibraryData(): LibraryEntity = LibraryEntity()

        override suspend fun fetchChapterText(contentRef: String): String {
            contentRefCalls += contentRef
            error?.let { throw it }
            return text
        }
    }

    /**
     * 让 `resolveSource` 把 [parser] 交给 [SCRIPT_SOURCE_URL] 这个归属，其余照既有 fixture 搭法。
     *
     * 假件与脚本 URL 绑死即可：本组用例锁的是「读取器怎么对待脚本正文」，不是「脚本规则怎么求值」
     * （后者在 lib_book_source 侧，见 ScriptBookParserTest）。
     */
    private fun readerWithParser(parser: BookParser): JsoupSourceReader =
        readerWith(FakeBookSourceManager(parsersBySourceUrl = mapOf(SCRIPT_SOURCE_URL to parser)))

    private fun scriptLocation() = BookLocation("book-1", BookFormat.NETWORK, SCRIPT_SOURCE_URL)

    @Test
    fun `脚本源正文抓取后落盘并按行切段`(): Unit = runTest {
        val parser = FakeBookContentParser("第一段\n第二段")
        val reader = readerWithParser(parser)

        val content = reader.readChapter(
            ChapterEntry(index = 0, title = "第一章", contentRef = "https://script.example.com/c1.html"),
            scriptLocation(),
        )

        assertEquals(listOf("第一段", "第二段"), content.paragraphs)
        assertTrue(
            "抓完必须落盘，否则每页翻读都在重联网",
            store.hasChapter(scriptLocation(), 0, "https://script.example.com/c1.html"),
        )
        assertEquals("取文用的定位符就是 entry 的 contentRef", listOf("https://script.example.com/c1.html"), parser.contentRefCalls)
    }

    /**
     * 脚本源空正文**不落盘**：与原生路径逐字同口径。
     *
     * 写下去就得到一个「看着已缓存」的空章文件，`hasChapter` 会让重试与后续阅读把它当成功短路，
     * 用户侧是「显示已下载、翻开是空白页」。
     */
    @Test
    fun `脚本源空正文不落盘返回空段落`(): Unit = runTest {
        val reader = readerWithParser(FakeBookContentParser("   "))
        val location = scriptLocation()

        val content = reader.readChapter(
            ChapterEntry(index = 0, title = "空章", contentRef = "https://script.example.com/c1.html"),
            location,
        )

        assertTrue(content.paragraphs.isEmpty())
        assertFalse(store.hasChapter(location, 0, "https://script.example.com/c1.html"))
    }

    @Test
    fun `脚本源类型化异常原样上抛不被裹成解析失败`(): Unit = runTest {
        val typed = JsEvaluationPendingException("text.1@@js:xxx")
        val reader = readerWithParser(FakeBookContentParser("", typed))

        val failure = runCatching {
            reader.readChapter(
                ChapterEntry(index = 0, title = "x", contentRef = "https://script.example.com/c1.html"),
                scriptLocation(),
            )
        }.exceptionOrNull()

        // 为什么不断言「同一个实例」：readChapter 跨了 withContext，协程调试的栈回溯增强会给出
        // 一个副本（实测 IllegalStateException 的副本还把原异常挂成 cause），实例身份在 runTest 下
        // 本就测不准，而它也不是本例要锁的东西。要锁的是「没有再套一层」——重裹的产物消息是
        // 「章节内容解析失败: <url>」，与这里逐字断言的原消息直接冲突，一眼可辨。
        assertEquals("消息必须一字不改地透出去（那就是给用户的真话）", typed.message, failure?.message)
        assertFalse(
            "不得裹成原生路径的「章节内容解析失败」（实际=${failure?.message}）",
            failure?.message.orEmpty().contains("章节内容解析失败"),
        )
    }
}
