package com.ebook.common.analyze.local

import com.ebook.common.store.BookStore
import com.ebook.db.entity.BookShelfEntity
import kotlinx.coroutines.flow.toList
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
import java.nio.charset.Charset

class TxtSourceReaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var store: BookStore
    private lateinit var reader: TxtSourceReader

    private val bookId = "a".repeat(32)
    private val location = BookLocation(bookId, BookFormat.TXT, BookShelfEntity.LOCAL_TAG)

    @Before
    fun setUp() {
        store = BookStore(tmp.newFolder("books"))
        reader = TxtSourceReader(store)
    }

    @Test
    fun `首行 BOM 不多切一章，标题与正文按顺序读回`() = runTest {
        val source = txt("\uFEFF第一章 起\n正文甲\n\n第二章 承\n正文乙")

        val entries = reader.buildChapters(BookSourceFile(source, reader.probeCharset(source)), sink()).toList()

        assertEquals(listOf(0, 1), entries.map { it.index })
        assertEquals(listOf("第一章 起", "第二章 承"), entries.map { it.title })
        assertEquals(listOf("正文甲", "正文乙"), entries.map { reader.readChapter(it, location).paragraphs.single() })
    }

    @Test
    fun `readChapter 返回无缩进段落与带缩进 displayText`() = runTest {
        val source = txt("第一章 起\n正文甲 保留空格\n正文乙")
        val entry = reader.buildChapters(BookSourceFile(source, "UTF-8"), sink()).toList().single()

        val content = reader.readChapter(entry, location)

        assertEquals("第一章 起", content.title)
        assertEquals(listOf("正文甲 保留空格", "正文乙"), content.paragraphs)
        assertEquals("\u3000\u3000正文甲 保留空格\n\u3000\u3000正文乙", content.displayText)
        assertFalse("段落数据里不该有缩进", content.paragraphs.any { it.startsWith("\u3000\u3000") })
    }

    @Test
    fun `readChapter 章文件缺失时返回空段落不抛异常`() = runTest {
        val content = reader.readChapter(ChapterEntry(5, "无", store.chapterRef(bookId, 5)), location)
        assertEquals(emptyList<String>(), content.paragraphs)
    }

    @Test
    fun `章文件保存切分后原文且 readChapter 原样交还不清洗`() = runTest {
        // spec §4 §8：章文件是"切分后、清洗前"的原文切片，清洗只在读取管线做一次。
        // 一旦这里改回清洗，行内空格与缩进信息就永久丢失（旧实现的不可逆损毁）
        val source = txt("第一章 起\n　　正文  双空格  \n\n　　第二段")
        val entry = reader.buildChapters(BookSourceFile(source, "UTF-8"), sink()).toList().single()

        val stored = store.readParagraphs(location, entry.index)
        assertEquals(listOf("　　正文  双空格  ", "　　第二段"), stored)
        assertEquals(stored, reader.readChapter(entry, location).paragraphs)
    }

    @Test
    fun `旧 GBK 原件经过探测和切章后中文保持原样`() = runTest {
        val paragraph = "风起云涌的年代，正文需要足够长才能被探测算法判定出编码特征。"
        val source = tmp.newFile("旧书.txt").apply {
            writeText("第一章 起\n$paragraph", Charset.forName("GBK"))
        }
        val input = BookSourceFile(source, reader.probeCharset(source))
        val entry = reader.buildChapters(input, sink()).toList().single()
        assertEquals(listOf(paragraph), reader.readChapter(entry, location).paragraphs)
    }

    @Test
    fun `不支持的历史编码在写入前报错并指出编码名`() = runTest {
        val input = BookSourceFile(txt("第一章\n正文"), "no-such-charset")
        val failure = runCatching { reader.buildChapters(input, sink()).toList() }.exceptionOrNull()
        assertTrue(failure is IOException && failure.message.orEmpty().contains(input.charset))
        assertFalse(store.chapterFile(location, 0).exists())
    }

    private fun sink() = object : ChapterSink {
        override suspend fun write(index: Int, paragraphs: List<String>): String {
            store.writeChapter(location, index, paragraphs)
            return store.chapterRef(bookId, index)
        }
    }

    private fun txt(content: String): File =
        File(tmp.root, "in.txt").apply { writeText(content, Charsets.UTF_8) }
}
