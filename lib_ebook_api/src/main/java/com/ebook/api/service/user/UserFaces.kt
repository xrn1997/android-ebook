package com.ebook.api.service.user

import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.entity.User

/** 登录与注册由登录模块使用。退出只负责撤销服务端凭据。 */
interface AccountSignIn {
    suspend fun login(request: LoginRequest): Result<LoginDTO>
    suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit>
    suspend fun register(request: RegisterRequest): Result<Unit>
    suspend fun logout(): Result<Unit>
}

interface AccountPassword {
    suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit>
    suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit>
    suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit>
}

interface AccountProfile {
    /** 只更新非空字段。 */
    suspend fun updateMe(request: UpdateUserRequest): Result<User>

    /** 返回可访问的头像地址。multipart 契约由网络适配器负责。 */
    suspend fun uploadAvatar(bytes: ByteArray, fileName: String): Result<String>
}

/** 刷新必须绕开普通请求的自动续期逻辑，防止刷新请求递归。取消原样传播。 */
interface SessionRefresh {
    suspend fun refresh(refreshToken: RefreshTokenRequest): TokenRefresh
}

sealed interface TokenRefresh {
    /** 旧协议可只更新 access token。 */
    data class Rotated(val accessToken: String, val refreshToken: String?) : TokenRefresh

    /** 收到明确的业务拒绝。 */
    data class Rejected(val code: String, val reason: String) : TokenRefresh

    /** 网络读写失败，无法确认服务端是否已轮换。 */
    data object TransportFailure : TokenRefresh

    /** 服务暂时不可用或成功响应缺少必要凭证。 */
    data object NotEstablished : TokenRefresh
}

/** 成功响应缺少必要载荷。调用方通过 [missingPayloadAs] 指定页面文案。 */
class MissingPayloadException(message: String) : Exception(message)

fun <T> Result<T>.missingPayloadAs(text: String): Result<T> =
    if (exceptionOrNull() is MissingPayloadException) Result.failure(MissingPayloadException(text)) else this
