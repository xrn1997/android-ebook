package com.ebook.common.util

import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.utils.CoroutineAdapter
import com.xrn1997.common.util.Logger

fun Throwable.userMessage(): String = when (this) {
    is RefreshUnavailableException -> "暂时无法确认登录状态，请稍后重试"
    else -> message.orEmpty()
}

/** 会话失效统一由宿主提示，其余失败交给页面展示。 */
fun reportFailure(
    tag: String,
    exception: Throwable,
    message: String = exception.userMessage(),
    onShow: (String) -> Unit,
) {
    if (CoroutineAdapter.isSessionExpiredHandled(exception)) {
        Logger.w(tag, "请求所属会话已失效")
        return
    }
    onShow(message.ifBlank { "操作失败，请稍后重试" })
}
