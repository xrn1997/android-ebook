package com.ebook.common.domain

import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.auth.SessionVersion
import com.ebook.api.auth.TokenRefresher
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.service.user.SessionRefresh
import com.ebook.api.service.user.TokenRefresh
import com.xrn1997.common.di.NetworkConfig
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class SessionTokenRefresher @Inject constructor(
    private val sessions: AndroidUserSessionManager,
    private val endpoint: Lazy<SessionRefresh>,
) : TokenRefresher {
    private val mutex = Mutex()

    override val version: SessionVersion get() = sessions.version

    // 只串行化刷新。请求在途时允许退出、重新登录和换址。
    override suspend fun refresh(expired: SessionVersion, supportsRecovery: Boolean): Boolean = mutex.withLock {
        val current = version
        if (!current.sameSession(expired)) return@withLock false
        // 本轮失败后，后续请求即使续期成功也不能重放旧请求。
        if (current.refreshFailedSince(expired)) throw RefreshUnavailableException()
        if (current !== expired) return@withLock true

        currentCoroutineContext().ensureActive()
        val result = try {
            sessions.prepareRefresh(expired, supportsRecovery)?.let { exchange(expired, it) }
        } catch (_: RefreshUnavailableException) {
            TokenRefresh.NotEstablished
        } catch (e: CancellationException) {
            sessions.recordRefreshFailure(expired)
            throw e
        }
        val refreshed = when (result) {
            is TokenRefresh.Rotated -> sessions.rotateIfCurrent(expired, result)
            TokenRefresh.TransportFailure, TokenRefresh.NotEstablished -> {
                sessions.recordRefreshFailure(expired)
                null
            }
            is TokenRefresh.Rejected, null -> {
                sessions.expireIfCurrent(expired)
                false
            }
        }
        currentCoroutineContext().ensureActive()
        refreshed ?: throw RefreshUnavailableException()
    }

    // 旧凭证可能已被消费。离页只取消业务请求，已开始的轮换要限时收完响应。
    private suspend fun exchange(expired: SessionVersion, request: RefreshTokenRequest): TokenRefresh =
        withContext(NonCancellable) {
            val budget = NetworkConfig.DEFAULT_TIMEOUT_MS
            withTimeoutOrNull(budget) {
                val api = endpoint.get()
                if (request.recoveryChallenge == null) return@withTimeoutOrNull api.refresh(request)

                // 首包无响应时，给带证明的恢复请求保留时间。
                val result = withTimeoutOrNull(budget / 2) { api.refresh(request) }
                if (result != null && result != TokenRefresh.TransportFailure) return@withTimeoutOrNull result
                val retry = sessions.prepareRefresh(expired, supportsRecovery = true)
                if (retry?.recoveryVerifier != null) api.refresh(retry) else result
            } ?: TokenRefresh.NotEstablished
        }
}
