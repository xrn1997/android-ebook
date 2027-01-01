package com.ebook.me.repository

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseStateStoreTest {
    @Test
    fun `重开时沿用已发现的版本 安装更新后角标消失`() {
        val app = installCurrentVersion("1.2.0")
        ReleaseStateStore(app).recordConclusion(ReleaseCheckResult("V1.3.0", "", null))
        assertTrue(ReleaseStateStore(app).hasUpdateAvailable)
        assertFalse(ReleaseStateStore(installCurrentVersion("1.3.0")).hasUpdateAvailable)
    }

    @Test
    fun `首次允许检查 此后距成功满七天才再次静默刷新`() {
        val app = installCurrentVersion("1.2.0")
        val start = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
        val state = ReleaseStateStore(app, start)
        assertTrue(state.shouldAutoRefresh())
        state.recordConclusion(ReleaseCheckResult("V1.2.0", "", null))
        fun dueAfter(delta: Duration) = ReleaseStateStore(app, Clock.offset(start, delta)).shouldAutoRefresh()
        assertFalse(dueAfter(Duration.ofDays(-1)))
        assertFalse(dueAfter(Duration.ofDays(7).minusMillis(1)))
        assertTrue(dueAfter(Duration.ofDays(7)))
    }
}
