package com.ebook.common.domain

import com.ebook.api.entity.Comment
import com.ebook.common.mapper.toBookComment
import org.junit.Assert.assertEquals
import org.junit.Test

class BookCommentTest {
    @Test
    fun `评论显示服务端的原始时分，无效日期留白`() {
        fun display(time: String) = Comment(addTime = time).toBookComment().displayTime

        assertEquals("2026-09-06 16:04", display("2026-09-06 16:04:56"))
        assertEquals("", display("2026-02-30 11:00:00"))
        assertEquals("", display("2026-01-01 11:00:00+08"))
        assertEquals("", display(""))
    }
}
