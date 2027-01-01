package com.ebook.api.auth

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 每个请求记住登录、凭证和续期轮次，无需持有令牌。 */
class SessionVersion private constructor(
    private val owner: Any,
    private val lastRefreshFailure: Any,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SessionVersion>

    constructor() : this(Any(), Any())

    fun rotated() = SessionVersion(owner, lastRefreshFailure)
    fun afterRefreshFailure() = SessionVersion(owner, Any())
    fun sameSession(other: SessionVersion) = owner === other.owner
    fun refreshFailedSince(other: SessionVersion) = lastRefreshFailure !== other.lastRefreshFailure
}

/** 未取得有效续期答复，当前登录仍可重试。 */
class RefreshUnavailableException : Exception()

interface TokenRefresher {
    val version: SessionVersion

    /** 轮换成功才允许重放。原会话失效返回 false，结果不明抛 [RefreshUnavailableException]。 */
    suspend fun refresh(expired: SessionVersion, supportsRecovery: Boolean): Boolean
}
