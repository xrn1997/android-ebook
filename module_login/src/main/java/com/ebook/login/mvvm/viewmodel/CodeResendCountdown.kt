package com.ebook.login.mvvm.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** 注册与找回密码共用服务端的 60 秒重发窗口。 */
internal class CodeResendCountdown(private val onTick: (Int) -> Unit) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        job?.cancel()
        val window = 60
        onTick(window)
        job = scope.launch {
            for (remaining in window - 1 downTo 0) {
                delay(1.seconds)
                onTick(remaining)
            }
        }
    }
}
