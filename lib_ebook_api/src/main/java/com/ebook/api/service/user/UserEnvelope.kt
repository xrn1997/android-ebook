package com.ebook.api.service.user

import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.entity.UploadResponse
import com.ebook.api.utils.CoroutineAdapter
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.dto.RespDTO
import com.xrn1997.common.util.Logger
import java.io.IOException
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException

/** 普通账号请求由 safeApiCall 处理业务码。只有回执允许成功响应没有载荷。 */
internal suspend fun <T : Any> CoroutineAdapter.concluding(
    what: String,
    apiCall: suspend () -> RespDTO<T>,
): Result<T> = safeApiCall(apiCall).mapCatching {
    it.data ?: throw MissingPayloadException("服务端未返回$what")
}

internal suspend fun CoroutineAdapter.avatarUrl(
    apiCall: suspend () -> RespDTO<UploadResponse>,
): Result<String> = concluding("头像地址", apiCall).mapCatching {
    it.url.takeIf(String::isNotBlank) ?: throw MissingPayloadException("服务端未返回头像地址")
}

internal suspend fun CoroutineAdapter.acknowledged(
    apiCall: suspend () -> RespDTO<Unit>,
): Result<Unit> = safeApiCall(apiCall).map { }

internal suspend fun requestTokenRefresh(
    request: RefreshTokenRequest,
    call: suspend () -> RespDTO<LoginDTO>,
): TokenRefresh = try {
    call().toTokenRefresh(request)
} catch (e: CancellationException) {
    throw e
} catch (_: IOException) {
    TokenRefresh.TransportFailure
} catch (e: HttpException) {
    if (e.code() == 502 || e.code() == 504) TokenRefresh.TransportFailure else TokenRefresh.NotEstablished
} catch (_: Exception) {
    Logger.w(TAG, "刷新请求未成立")
    TokenRefresh.NotEstablished
}

private fun RespDTO<LoginDTO>.toTokenRefresh(request: RefreshTokenRequest): TokenRefresh {
    if (code == ErrorCode.USER_ERROR_A0230.code || code == ErrorCode.USER_ERROR_A0201.code) {
        Logger.w(TAG, "刷新被服务端拒绝")
        return TokenRefresh.Rejected(code, error)
    }
    if (code != ErrorCode.SUCCESS.code) return TokenRefresh.NotEstablished
    val access = data?.token?.takeIf(String::isNotBlank) ?: return TokenRefresh.NotEstablished
    val refresh = data?.refreshToken?.takeIf(String::isNotBlank)
    // 约定轮换后，沿用旧值会丢掉唯一可用的恢复证明。
    val rotating = request.recoveryChallenge != null || request.recoveryVerifier != null
    if (rotating && (refresh == null || refresh == request.refreshToken)) return TokenRefresh.NotEstablished
    return TokenRefresh.Rotated(access, refresh)
}

private const val TAG = "UserEnvelope"
