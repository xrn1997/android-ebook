package com.ebook.book.reader

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderTextAnchorTest {
    @Test
    fun `上下文窗口按 UTF16 计数且不把代理对拆成两个替换字符`() {
        val prefix = "字".repeat(63)
        val text = prefix + "📚" + "余"
        val anchor = requireNotNull(ReaderTextAnchor.at(text, 0))
        val expected = MessageDigest.getInstance("SHA-256").digest(prefix.toByteArray()).toHexString()
        assertEquals(expected, anchor.contextSha256)
        assertNull(ReaderTextAnchor.at(text, 64))
        assertNull(ReaderTextAnchor.at(text, -1))
        assertNull(ReaderTextAnchor.at(text, Int.MAX_VALUE))
        assertNull(ReaderTextAnchor.at(text, text.length))
    }

    @Test
    fun `不同每屏行数、前后哨兵和区间边界都按正文首行换算`() {
        val text = "abcdefghijklmnop"
        val source = ReaderPageWindow(text, listOf(0, 3, 6, 9, 12, 15), 2)
        val other = ReaderPageWindow(text, listOf(0, 4, 8, 12), 1)
        assertEquals(1, other.pageFor(requireNotNull(source.anchorAt(1))))
        assertEquals(3, other.pageFor(requireNotNull(source.anchorAt(-2))))
        assertEquals(0, other.pageFor(requireNotNull(source.anchorAt(-1))))
        assertNull(ReaderPageWindow("", emptyList(), 2).anchorAt(0))
        assertNull(source.pageFor(ReaderTextAnchor(Int.MAX_VALUE, "a".repeat(64))))
    }
}
