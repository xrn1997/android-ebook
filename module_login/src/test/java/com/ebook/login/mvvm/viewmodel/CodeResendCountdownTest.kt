package com.ebook.login.mvvm.viewmodel

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CodeResendCountdownTest {
    @Test
    fun `重发后重新等待完整的六十秒 旧计时器不能提前解锁`() = runTest {
        var remaining = 0
        val countdown = CodeResendCountdown { remaining = it }
        countdown.start(this)
        advanceTimeBy(30_500)
        countdown.start(this)
        assertEquals(60, remaining)
        advanceTimeBy(59_999)
        assertEquals(1, remaining)
        advanceUntilIdle()
        assertEquals(0, remaining)
    }
}
