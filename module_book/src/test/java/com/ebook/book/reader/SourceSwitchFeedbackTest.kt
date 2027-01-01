package com.ebook.book.reader

import com.ebook.common.repository.BookAlreadyOnShelfException
import com.ebook.source.analyze.BookSourceNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceSwitchFeedbackTest {

    @Test
    fun `目标书源不存在时报书源失效`(): Unit = assertEquals(
        SwitchFailureHint.SourceInvalid,
        switchFailureHintOf(BookSourceNotFoundException("https://a.example.com", detail = "换源目标"))
    )

    @Test
    fun `网络与解析类失败归入兜底那句`(): Unit = assertEquals(
        SwitchFailureHint.Generic,
        switchFailureHintOf(IllegalStateException("读取超时"))
    )

    @Test
    fun `目标已在书架上报独立那句而不是兜底失败`(): Unit = assertEquals(
        SwitchFailureHint.AlreadyOnShelf,
        switchFailureHintOf(BookAlreadyOnShelfException("https://b.example/book/99.html"))
    )
}
