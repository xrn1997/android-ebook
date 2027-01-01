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
import com.xrn1997.common.dto.RespDTO
import okhttp3.MultipartBody
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part

internal const val REFRESH_PATH = "/api/auth/refresh"

interface UserService {
    @POST("/api/auth/login")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun login(@Body request: LoginRequest): RespDTO<LoginDTO>

    @POST("/api/auth/send-code")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun sendRegisterCode(@Body request: SendCodeRequest): RespDTO<Unit>

    @POST("/api/auth/register")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun register(@Body request: RegisterRequest): RespDTO<Unit>

    @POST(REFRESH_PATH)
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun refreshToken(@Body refreshToken: RefreshTokenRequest): RespDTO<LoginDTO>

    @POST("/api/auth/logout")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun logout(): RespDTO<Unit>

    @PUT("/api/users/me/password")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun modifyPwd(@Body request: ModifyPwdRequest): RespDTO<Unit>

    @POST("/api/auth/forgot-password/send-code")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun sendForgotPasswordCode(@Body request: SendCodeRequest): RespDTO<Unit>

    @POST("/api/auth/forgot-password/reset")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun resetPassword(@Body request: ResetPasswordRequest): RespDTO<Unit>

    @PUT("/api/users/me")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun updateMe(@Body request: UpdateUserRequest): RespDTO<User>

    @Multipart
    @POST("/api/uploads/avatar")
    suspend fun uploadAvatar(@Part avatar: MultipartBody.Part): RespDTO<UploadResponse>
}
