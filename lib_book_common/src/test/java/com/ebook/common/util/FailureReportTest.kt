package com.ebook.common.util

import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.utils.CoroutineAdapter
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureReportTest {

    @Test
    fun `会话过期由宿主提示，续期结果不明时页面提示一次`() {
        reportFailure("test", CoroutineAdapter.SessionExpiredException("A0230")) { error("重复提示") }
        val shown = mutableListOf<String>()
        reportFailure("test", RefreshUnavailableException()) { shown += it }
        assertTrue(shown.single().isNotBlank())
    }

    @Test
    fun `保留业务和本地错误提示，无消息时仍给出反馈`() {
        val shown = mutableListOf<String>()

        reportFailure("test", CoroutineAdapter.ApiException("A0158", "昵称已被占用")) { shown += it }
        reportFailure("test", IOException("网络不可达")) { shown += it }
        assertEquals(listOf("昵称已被占用", "网络不可达"), shown)
        shown.clear()
        reportFailure("test", IOException()) { shown += it }
        assertTrue(shown.single().isNotBlank())
    }
}
