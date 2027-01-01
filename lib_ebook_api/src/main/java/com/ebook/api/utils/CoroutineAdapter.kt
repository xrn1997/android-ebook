package com.ebook.api.utils

import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.auth.SessionVersion
import com.ebook.api.auth.TokenRefresher
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.dto.RespDTO
import com.xrn1997.common.http.ExceptionHandler.handleException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Retrofit 在调用协程创建 Call，OkHttp 可能稍后在另一线程取到新的账号凭据。 */
internal class RequestSession(
    private val currentVersion: () -> SessionVersion,
    private val check: () -> Boolean,
) {
    @Volatile
    var supportsRecovery = false

    @Volatile
    var sentVersion: SessionVersion? = null
        private set

    fun isCurrent() = check()

    fun captureOutbound() {
        sentVersion = currentVersion()
    }

    companion object {
        val current = ThreadLocal<RequestSession>()
    }
}

@Singleton
class CoroutineAdapter @Inject constructor(private val refresher: TokenRefresher) {
    suspend fun <T> safeApiCall(apiCall: suspend () -> RespDTO<T>): Result<RespDTO<T>> {
        val expired = ErrorCode.USER_ERROR_A0230.code
        val original = refresher.version
        // 上传后改资料、分批同步等多次请求都属于启动该操作时的账号。
        val owner = currentCoroutineContext()[SessionVersion] ?: original
        if (!owner.sameSession(original)) return Result.failure(SessionExpiredException(expired))
        val session = RequestSession(refresher::version) { owner.sameSession(refresher.version) }
        return try {
            withContext(Dispatchers.IO + RequestSession.current.asContextElement(session)) {
                if (!session.isCurrent()) return@withContext Result.failure(SessionExpiredException(expired))
                var response = apiCall()
                if (response.code == expired) {
                    val expiredVersion = session.sentVersion?.takeIf { owner.sameSession(it) } ?: original
                    if (!refresher.refresh(expiredVersion, session.supportsRecovery) || !session.isCurrent()) {
                        return@withContext Result.failure(SessionExpiredException(expired))
                    }
                    response = apiCall()
                }
                when {
                    !session.isCurrent() -> Result.failure(SessionExpiredException(expired))
                    response.code == ErrorCode.SUCCESS.code -> Result.success(response)
                    else -> Result.failure(ApiException(response.code, response.error))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = when {
                !session.isCurrent() -> SessionExpiredException(expired)
                e is RefreshUnavailableException || e is ServerAddressNotConfiguredException -> e
                else -> handleException(e)
            }
            Result.failure(failure)
        }
    }

    class ApiException(val code: String, override val message: String) : Exception(message)

    class SessionExpiredException(val code: String) : Exception("请求所属会话已失效")

    companion object {
        fun isSessionExpiredHandled(exception: Throwable): Boolean = exception is SessionExpiredException
    }
}
