package com.ebook.book.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterSelectionTest {

    @Test
    fun `倒序时最新章在首行，定位后仍能打开原章`() {
        assertEquals(2999, originalIndexAt(count = 3000, descending = true, position = 0))
        for (descending in listOf(false, true)) {
            val row = displayPositionOf(count = 3000, descending = descending, originalIndex = 23)
            assertEquals(if (descending) 2976 else 23, row)
            assertEquals(23, originalIndexAt(count = 3000, descending = descending, position = row))
        }
    }

    @Test
    fun `范围包含首尾并允许空白，拒绝缺失、非数字、逆序和越界章号`() {
        assertEquals(0..0, parseChapterRange("1", "1", total = 1))
        assertEquals(4..9, parseChapterRange(" 5 ", "10", total = 10))
        for ((from, to) in listOf("" to "1", "1" to "十", "5" to "2", "0" to "2", "1" to "11")) {
            assertNull("$from..$to", parseChapterRange(from, to, total = 10))
        }
        assertNull(parseChapterRange("1", "1", total = 0))
    }

    @Test
    fun `范围优先取勾选边界，否则从焦点章或首章开始取最多五十章`() {
        assertEquals(4..7, defaultRangeSelection(200, selected = setOf(7, 4), focusChapter = 100))
        assertEquals(100..149, defaultRangeSelection(200, emptySet(), focusChapter = 100))
        assertEquals(0..49, defaultRangeSelection(200, emptySet(), focusChapter = -1))
        assertEquals(8..9, defaultRangeSelection(10, emptySet(), focusChapter = 8))
        assertNull(defaultRangeSelection(0, emptySet(), focusChapter = -1))
    }
}
