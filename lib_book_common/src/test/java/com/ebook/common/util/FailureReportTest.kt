package com.ebook.common.util

import com.ebook.api.utils.CoroutineAdapter
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [reportFailure] 的分支测试：锁住「会话过期已被全局处置 → 本处静默」这条不变量。
 *
 * 之所以值得单独锁：返回值不是装饰——「我的评论」页按它决定覆盖层形态（过期时不摆
 * 「暂无数据」，交给全局跳转处置），而整条收口的存在理由就是「过期不重复弹提示」。
 * 若哪天有人把判断写反，这里会红；只测 `userMessage` 测不到它。
 */
class FailureReportTest {

    @Test
    fun `会话过期的失败被判定为已全局处置，本处不得再弹提示`() {
        val shown = mutableListOf<String>()

        val silenced = reportFailure(
            tag = "FailureReportTest",
            exception = CoroutineAdapter.SessionExpiredException(code = "A0230"),
        ) { shown += it }

        assertTrue("过期失败必须走静默分支", silenced)
        assertTrue("过期失败不得回调提示", shown.isEmpty())
    }

    @Test
    fun `业务异常与本地异常都不属于静默分支，交给提示出口`() {
        val shown = mutableListOf<String>()

        val apiSilenced = reportFailure(
            tag = "FailureReportTest",
            exception = CoroutineAdapter.ApiException(code = "A0158", message = "昵称已被占用"),
        ) { shown += it }
        val localSilenced = reportFailure(
            tag = "FailureReportTest",
            exception = IOException("网络不可达"),
        ) { shown += it }

        assertFalse("业务异常要提示", apiSilenced)
        assertFalse("本地异常要提示", localSilenced)
        assertEquals(listOf("昵称已被占用", "网络不可达"), shown)
    }
}
