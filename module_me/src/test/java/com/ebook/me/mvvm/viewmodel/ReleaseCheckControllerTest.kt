package com.ebook.me.mvvm.viewmodel

import com.ebook.me.repository.ReleaseCheckResult
import com.ebook.me.repository.ReleaseStateStore
import com.ebook.me.repository.installCurrentVersion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseCheckControllerTest {
    private val newer = ReleaseCheckResult("V1.1.0", "notes", null)

    @Test
    fun `静默检查只更新角标 限频期间仍可手动检查`() = runTest {
        val state = ReleaseStateStore(installCurrentVersion("1.0.0"))
        var calls = 0
        val controller = ReleaseCheckController(state, { calls++; newer }, this)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(UpdateState.Idle, controller.uiState.value)
        assertTrue(controller.hasUpdateAvailable.value)

        controller.refresh()
        advanceUntilIdle()
        assertEquals(1, calls)
        controller.check()
        advanceUntilIdle()
        assertEquals(UpdateState.HasUpdate(newer), controller.uiState.value)
        assertEquals(2, calls)
    }

    @Test
    fun `关窗后迟到的版本不能写入角标或占用限频窗口`() = runTest {
        val state = ReleaseStateStore(installCurrentVersion("1.0.0"))
        val gate = CompletableDeferred<ReleaseCheckResult>()
        val controller = ReleaseCheckController(state, { withContext(NonCancellable) { gate.await() } }, this)
        controller.check()
        runCurrent()
        assertEquals(UpdateState.Checking, controller.uiState.value)
        controller.consumeDialog()
        gate.complete(newer)
        advanceUntilIdle()
        assertEquals(UpdateState.Idle, controller.uiState.value)
        assertFalse(state.hasUpdateAvailable)
        assertTrue(state.shouldAutoRefresh())
    }

    @Test
    fun `检查失败与装机版本无效都不记成功时间`() = runTest {
        for ((local, response) in listOf("1.0.0" to null, "unknown" to newer)) {
            val state = ReleaseStateStore(installCurrentVersion(local))
            val controller = ReleaseCheckController(state, { response }, this)
            controller.check()
            advanceUntilIdle()
            assertEquals(UpdateState.CheckError, controller.uiState.value)
            assertTrue(state.shouldAutoRefresh())
        }
    }
}
