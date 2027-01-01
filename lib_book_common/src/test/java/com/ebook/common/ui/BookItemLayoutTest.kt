package com.ebook.common.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class BookItemLayoutTest {
    @Test
    fun `正文只显示能完整容纳的行，底行缺席时释放空间`() {
        fun lines(bottom: Int) = bookItemLineCount(
            columnHeight = 72.dp, nameLine = 24.dp, bottomLine = bottom.dp, lineHeight = 20.dp, spacing = 4.dp,
        )
        assertEquals(2, lines(0))
        assertEquals(1, lines(20))
        assertEquals(0, lines(28))
    }

    @Test
    fun `边界留出字形余量，行高无效或没有空间时不渲染`() {
        assertEquals(1, bookItemLineCount(68.5.dp, 20.dp, 16.dp, 16.dp))
        assertEquals(0, bookItemLineCount(76.dp, 20.dp, 16.dp, 0.dp))
        assertEquals(0, bookItemLineCount(76.dp, 40.dp, 40.dp, 16.dp))
    }
}
