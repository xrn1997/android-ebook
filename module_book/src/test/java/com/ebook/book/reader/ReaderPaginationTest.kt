package com.ebook.book.reader

import com.ebook.db.event.DBCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [ReaderPageWindow] 的纯函数回归：切片边界、哨兵页码与结尾换行处置。
 *
 * 这些判定原先埋在 [com.ebook.book.reader.ReadBookActivity.loadPage] 里，只有经过 Activity
 * 才能触发；提成值对象后可以在纯 JVM 下锁住「末页不越界」与「页首尾相接不丢字」。
 */
class ReaderPageWindowTest {

    @Test
    fun `最后一页按剩余行切片而不是越界`() {
        val window = ReaderPageWindow("abcdefghij", listOf(0, 2, 4, 6, 8), pageLineCount = 2)

        assertEquals("ij", window.slice(4))
    }

    @Test
    fun `哨兵页码 BEGIN 落到第一页 END 落到最后一页`() {
        val window = ReaderPageWindow("abcdefghij", listOf(0, 2, 4, 6, 8), pageLineCount = 2)

        assertEquals(0, window.resolvePageIndex(DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN))
        assertEquals(2, window.resolvePageIndex(DBCode.BookContentView.DUR_PAGE_INDEX_END))
    }

    @Test
    fun `普通页码越界时钳到最后一页`() {
        val window = ReaderPageWindow("abcdefghij", listOf(0, 2, 4, 6, 8), pageLineCount = 2)

        assertEquals(2, window.resolvePageIndex(99))
        assertEquals(0, window.resolvePageIndex(-3))
    }

    @Test
    fun `页文本去掉结尾换行但保留段间换行`() {
        val window = ReaderPageWindow("ab\ncd\n", listOf(0, 3), pageLineCount = 2)

        assertEquals("ab\ncd", window.slice(0))
    }

    @Test
    fun `行集为空时页数为零且切片为空`() {
        val window = ReaderPageWindow("", emptyList(), pageLineCount = 2)

        assertEquals(0, window.pageCount)
        assertEquals("", window.slice(0))
    }
}

/**
 * [ReaderPagination] 的状态机回归：一次实测落定行数与块高、排版缓存只算一次、
 * 换模式换算按行号而不是屏号。
 */
class ReaderPaginationTest {

    private class FakeLayoutEngine(
        private val metrics: ReaderBlockMetrics? = ReaderBlockMetrics(lineCount = 10, heightPx = 100),
        private val lineStarts: List<Int> = (0 until 10).toList(),
        override val fontSizeSp: Float = 18f,
    ) : ReaderLayoutEngine {
        var layoutCalls = 0

        override fun measureBlock(widthPx: Int, viewportHeightPx: Int) = metrics

        override fun lineStartOffsets(text: String, widthPx: Int): List<Int> {
            layoutCalls++
            return lineStarts
        }
    }

    @Test
    fun `尺寸未就绪或测量失败时仍按上一次有效排版切页`() {
        val pagination = ReaderPagination()
        val engine = FakeLayoutEngine(ReaderBlockMetrics(2, 37))
        assertEquals(ReaderBlockMetrics(2, 37), pagination.measure(engine, 100, 200))
        assertNull(pagination.measure(engine, 0, 200))
        assertNull(pagination.measure(FakeLayoutEngine(metrics = null), 120, 200))
        assertEquals("23", pagination.paginate("0123456789", "chapter")?.slice(1))
    }

    @Test
    fun `同一排版翻页复用结果 改字号或宽度重排`() {
        val engine = FakeLayoutEngine(metrics = ReaderBlockMetrics(lineCount = 2, heightPx = 100))
        val pagination = ReaderPagination()
        pagination.measure(engine, 100, 200)

        val first = pagination.paginate("0123456789", "chapter-1")
        val second = pagination.paginate("0123456789", "chapter-1")

        assertEquals(1, engine.layoutCalls)
        assertEquals(5, first?.pageCount)
        assertEquals(5, second?.pageCount)

        val larger = FakeLayoutEngine(fontSizeSp = 22f)
        pagination.measure(larger, 100, 200)
        pagination.paginate("0123456789", "chapter-1")
        pagination.measure(larger, 120, 200)
        pagination.paginate("0123456789", "chapter-1")
        assertEquals(2, larger.layoutCalls)
    }

    @Test
    fun `同址等长正文刷新后按新换行位置切页`() {
        val pagination = ReaderPagination()
        pagination.measure(object : ReaderLayoutEngine {
            override val fontSizeSp = 18f
            override fun measureBlock(widthPx: Int, viewportHeightPx: Int) = ReaderBlockMetrics(1, 30)
            override fun lineStartOffsets(text: String, widthPx: Int) = listOf(0, text.indexOf('\n') + 1)
        }, 100, 100)

        assertEquals("乙丙", pagination.paginate("甲\n乙丙", "shared")?.slice(1))
        assertEquals("丙", pagination.paginate("甲乙\n丙", "shared")?.slice(1))
    }

    @Test
    fun `paginate 内容为空时返回 null`() {
        val engine = FakeLayoutEngine()
        val pagination = ReaderPagination()
        pagination.measure(engine, 100, 200)

        assertNull(pagination.paginate("", "chapter-1"))
        assertEquals(0, engine.layoutCalls)
    }

    @Test
    fun `切换模式按行号定位并保留尚在加载的章末目标`() {
        val pagination = ReaderPagination()

        assertEquals(4, pagination.convertPageIndex(2, 10, 5))
        val end = DBCode.BookContentView.DUR_PAGE_INDEX_END
        assertEquals(end, pagination.convertPageIndex(end, 10, 5))
        assertEquals(0, pagination.convertPageIndex(2, 0, 5))
    }
}
