package com.ebook.common.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** 一次登录拥有一组页面请求。轮换凭据和修改资料不改变登录，同 UID 重登会产生新的归属。 */
class SignedInPage private constructor(
    private val scope: CoroutineScope,
    private val sessions: SessionReader,
    private val owner: SignedInUser?,
) {
    constructor(scope: CoroutineScope, sessions: SessionReader) :
        this(scope, sessions, sessions.currentUser.value?.takeIf { it.userId > 0 })

    private val requests = SupervisorJob(scope.coroutineContext.job)

    val currentOwner: SignedInUser?
        get() = owner?.takeIf { requests.isActive && sessions.currentUser.value === it }

    fun isCurrent() = currentOwner != null

    /** 挂起后继续请求、提交文件或发布结果前复核，不等会话流的下一次通知。 */
    suspend fun ensureCurrent() {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException()
    }

    /** 详情类页面只服务打开时的登录。 */
    fun closeOnChange(close: () -> Unit) {
        scope.launch {
            sessions.currentUser.first { owner == null || it !== owner }
            requests.cancel()
            close()
        }
    }

    fun launch(action: suspend () -> Unit): Job? {
        val user = currentOwner ?: return null
        return scope.launch(requests + user.session) {
            ensureCurrent()
            action()
        }
    }

    internal fun <T> request(
        call: suspend (SignedInUser) -> Result<T>,
        complete: (Result<T>) -> Unit,
    ): Job? {
        val user = currentOwner ?: return null
        return launch {
            val result = call(user)
            ensureCurrent()
            complete(result)
        }
    }

    companion object {
        /** 可留在栈中的页面每次重登都重新绑定。旧任务即使迟到，也只持有旧实例。 */
        fun follow(scope: CoroutineScope, sessions: SessionReader, reset: (SignedInPage?) -> Unit) {
            scope.launch {
                var previous: SignedInPage? = null
                sessions.currentUser.collect { user ->
                    previous?.requests?.cancel()
                    previous = user?.takeIf { it.userId > 0 }?.let { SignedInPage(this, sessions, it) }
                    reset(previous)
                }
            }
        }
    }
}
