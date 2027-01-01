package com.ebook.common.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** 绑定打开页面时的那次登录。换号或重新登录都取消旧请求，排队中的操作也不能借用新凭据。 */
internal class SignedInPage(
    private val scope: CoroutineScope,
    private val sessions: SessionReader,
    close: () -> Unit,
) {
    private val owner = sessions.currentUser.value?.takeIf { it.userId > 0 }
    private val requests = SupervisorJob(scope.coroutineContext.job)

    val currentOwner: SignedInUser?
        get() = owner?.takeIf { requests.isActive && sessions.currentUser.value === it }

    init {
        scope.launch {
            sessions.currentUser.first { owner == null || it !== owner }
            requests.cancel()
            close()
        }
    }

    fun <T> request(
        call: suspend (SignedInUser) -> Result<T>,
        complete: (Result<T>) -> Unit,
    ): Job? {
        val user = currentOwner ?: return null
        return scope.launch(requests + user.session) {
            if (currentOwner !== user) return@launch
            val result = call(user)
            if (currentOwner === user) complete(result)
        }
    }
}
