package com.ebook.api.service.user

import com.ebook.api.RetrofitBuilder
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.entity.User
import com.ebook.api.utils.CoroutineAdapter
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

@Singleton
class UserNetwork @Inject constructor(
    retrofitBuilder: RetrofitBuilder,
    serverAddressStore: ServerAddressStore,
    private val coroutineAdapter: CoroutineAdapter,
) : AccountSignIn, AccountPassword, AccountProfile, SessionRefresh {

    // 首次调用时检查进程生效地址，未配置服务器不影响离线阅读。
    private val networkApi: UserService by lazy {
        val baseUrl = serverAddressStore.effective()?.baseUrl
            ?: throw ServerAddressNotConfiguredException()
        retrofitBuilder.getRetrofitObject(baseUrl).create(UserService::class.java)
    }

    override suspend fun login(request: LoginRequest): Result<LoginDTO> =
        coroutineAdapter.concluding("登录会话") { networkApi.login(request) }

    override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.sendRegisterCode(request) }

    override suspend fun register(request: RegisterRequest): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.register(request) }

    override suspend fun logout(): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.logout() }

    override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.modifyPwd(request) }

    override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.sendForgotPasswordCode(request) }

    override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> =
        coroutineAdapter.acknowledged { networkApi.resetPassword(request) }

    override suspend fun updateMe(request: UpdateUserRequest): Result<User> =
        coroutineAdapter.concluding("更新后的用户资料") { networkApi.updateMe(request) }

    override suspend fun uploadAvatar(bytes: ByteArray, fileName: String): Result<String> =
        coroutineAdapter.avatarUrl {
            // 两条选图路径均先裁剪为 JPEG。
            val body = bytes.toRequestBody("image/jpeg".toMediaType())
            networkApi.uploadAvatar(MultipartBody.Part.createFormData("avatar", fileName, body))
        }

    override suspend fun refresh(refreshToken: RefreshTokenRequest): TokenRefresh =
        requestTokenRefresh(refreshToken) { networkApi.refreshToken(refreshToken) }
}
