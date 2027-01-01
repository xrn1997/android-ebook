package com.ebook.source.sandbox

import com.ebook.db.entity.BookShelfEntity
import com.ebook.source.analyze.ScriptBookParser
import com.ebook.source.script.RuleObjectKind
import com.ebook.source.script.ScriptRuleSet
import com.ebook.source.script.ScriptTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runners.model.MultipleFailureException
import java.io.File

/** 使用真实内核和本地响应，离线回放 [ScriptedCorpusRecorderTest] 录制的书源。 */
class ScriptedCorpusReplayTest {

    @Test
    fun `语料夹具逐条回放四链`() = runTest {
        assumeTrue("libebook_js 未加载：先跑 :lib_book_source:buildDesktopJsLib（${QuickJsNative.loadError}）", QuickJsNative.loaded)
        // 录制完成才会写入 expect.json，忽略中断录制留下的空目录。
        val root = javaClass.classLoader?.getResource("scripted_corpus")?.let { File(it.toURI()) }
        val dirs = root?.listFiles()?.filter { it.resolve("expect.json").isFile }.orEmpty()
        assumeTrue("scripted_corpus 下还没有夹具（用 ScriptedCorpusRecorderTest 录）", dirs.isNotEmpty())

        val failures = mutableListOf<Throwable>()
        for (dir in dirs) {
            try {
                replay(dir)
            } catch (t: Throwable) {
                if (t is CancellationException || t is Error && t !is AssertionError) throw t
                failures += AssertionError("回放失败 ${dir.name}", t)
            }
        }
        MultipleFailureException.assertEmpty(failures)
    }

    private suspend fun replay(dir: File) {
        val expect = Json.parseToJsonElement(dir.resolve("expect.json").readText()).jsonObject
        fun expected(stage: String, key: String) = expect.getValue(stage).jsonObject.getValue(key).jsonPrimitive.content

        val pages = loadMap(dir.resolve("pages.json"))
        val sandbox = loadMap(dir.resolve("sandbox.json"))
        val raw = dir.resolve("source.json").readText()
        val parser = ScriptBookParser(
            raw,
            ScriptTransport { pages[it.url].orEmpty() },
            DirectJsRuntime.replayHost(sandbox),
            ScriptTransport { sandbox[it.url].orEmpty() },
        )
        val books = parser.searchBook(expect.getValue("keyword").jsonPrimitive.content, 1)
        assertTrue("搜索无结果", books.isNotEmpty())
        val first = books.first()
        assertEquals("搜索书名", expected("search", "firstName"), first.name)
        assertEquals("搜索详情地址", expected("search", "firstUrl"), first.noteUrl)

        val shelf = BookShelfEntity().apply {
            noteUrl = first.noteUrl
            tag = first.tag
        }
        val info = parser.getBookInfo(shelf)
        assertEquals("详情书名", expected("detail", "name"), info.bookInfo?.name)

        val chapters = parser.getChapterList(shelf).data.chapterList
        assertEquals("目录章节数", expected("toc", "count").toInt(), chapters.size)
        val chapter = chapters.first()
        assertEquals("首章名", expected("toc", "firstChapterName"), chapter.durChapterName)
        assertEquals("首章正文定位符", expected("toc", "firstContentRef"), chapter.contentRef)

        val text = parser.fetchChapterText(chapter.contentRef)
        val length = expect.getValue("content").jsonObject["length"]?.jsonPrimitive?.content?.toInt()
        if (length != null) {
            assertEquals("正文长度", length, text.length)
        } else {
            val minLength = expected("content", "minLength").toInt()
            if (text.length < minLength) {
                val rule = ScriptRuleSet.load(raw).rule(RuleObjectKind.CONTENT, "content").orEmpty()
                assertTrue("正文短于录制结果", "@all" in rule)
                assertEquals("按录制时的 HTML 实体计数仍有差异", minLength, recordedHtmlLength(text))
            }
        }
        assertTrue("正文开头与录制时不符", text.take(60) == expected("content", "sample"))
    }

    // 早期 @all 录制把低 16 位恰好落入代理区的增补码点写成十六进制实体。
    // 只在回放旧样本时按该表示精确计数，不给正文截断留容差。
    private fun recordedHtmlLength(text: String): Int = text.codePoints().map { cp ->
        if (Character.isSupplementaryCodePoint(cp) && cp.toChar().isSurrogate()) {
            "&#x${cp.toString(16)};".length
        } else Character.charCount(cp)
    }.sum()

    @Test
    fun `旧 HTML 长度只补计受影响的码点，少一个字仍不匹配`() {
        val text = "甲\uD836\uDC00📖乙"
        val expected = "甲&#x1d800;📖乙".length
        assertEquals(expected, recordedHtmlLength(text))
        assertEquals(expected - 1, recordedHtmlLength(text.dropLast(1)))
    }

    private fun loadMap(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return Json.parseToJsonElement(file.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
    }
}
