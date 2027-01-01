package com.ebook.api.service.user

import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.entity.UploadResponse
import com.ebook.api.entity.User
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.api.utils.MockAssets
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.dto.RespDTO
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 任一文本入参为 fail 时回放业务拒绝。响应处理与真实账号接口共用。 */
@Singleton
class MockUserNetwork @Inject constructor(
    private val assets: MockAssets,
    private val adapter: CoroutineAdapter,
) : AccountSignIn, AccountPassword, AccountProfile, SessionRefresh {

    override suspend fun login(request: LoginRequest): Result<LoginDTO> =
        adapter.concluding("登录会话") { response(MockAssets.LOGIN, request.email, request.password) }

    override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> =
        adapter.acknowledged { response("user_send_code.json", request.email) }

    override suspend fun register(request: RegisterRequest): Result<Unit> =
        adapter.acknowledged { response("user_register.json", request.email, request.code, request.password) }

    override suspend fun logout(): Result<Unit> =
        adapter.acknowledged { response("user_logout.json") }

    override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> =
        adapter.acknowledged { response("user_modify_pwd.json", request.oldPassword, request.newPassword) }

    override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> = sendRegisterCode(request)

    override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> =
        adapter.acknowledged { response("user_reset_password.json", request.email, request.code, request.newPassword) }

    override suspend fun updateMe(request: UpdateUserRequest): Result<User> =
        adapter.concluding("更新后的用户资料") {
            if (reject(request.nickname, request.avatar, request.email, request.username)) {
                assets.read<RespDTO<User>>(REJECTED)
            } else {
                val user = assets.user
                RespDTO(
                    code = ErrorCode.SUCCESS.code,
                    data = user.copy(
                        nickname = request.nickname ?: user.nickname,
                        image = request.avatar ?: user.image,
                        email = request.email ?: user.email,
                        username = request.username ?: user.username,
                    ),
                )
            }
        }

    override suspend fun uploadAvatar(bytes: ByteArray, fileName: String): Result<String> =
        adapter.avatarUrl {
            if (reject(fileName)) assets.read<RespDTO<UploadResponse>>(REJECTED)
            else RespDTO(code = ErrorCode.SUCCESS.code, data = UploadResponse("file:///android_asset/avatar.png"))
        }

    override suspend fun refresh(refreshToken: RefreshTokenRequest): TokenRefresh =
        requestTokenRefresh(refreshToken) {
            if (reject(refreshToken.refreshToken)) {
                RespDTO(code = ErrorCode.USER_ERROR_A0230.code, error = "会话已过期")
            } else {
                withContext(Dispatchers.IO) { assets.read<RespDTO<LoginDTO>>("user_refresh_token.json") }
            }
        }

    private inline fun <reified T> response(file: String, vararg inputs: String?): RespDTO<T> =
        assets.read(if (reject(*inputs)) REJECTED else file)

    private fun reject(vararg inputs: String?) = inputs.any { it?.trim().equals("fail", ignoreCase = true) }

    private companion object {
        const val REJECTED = "user_rejected.json"
    }
}
