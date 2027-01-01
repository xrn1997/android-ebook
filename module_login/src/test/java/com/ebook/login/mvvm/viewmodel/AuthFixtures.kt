package com.ebook.login.mvvm.viewmodel

import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.service.user.AccountPassword
import com.ebook.api.service.user.AccountSignIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher

internal fun <T> TestScope.record(events: Flow<T>): List<T> {
    val received = mutableListOf<T>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { events.collect { received += it } }
    return received
}

internal object NoSignIn : AccountSignIn {
    override suspend fun login(request: LoginRequest): Result<LoginDTO> = error("unexpected login")
    override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> = error("unexpected code")
    override suspend fun register(request: RegisterRequest): Result<Unit> = error("unexpected registration")
    override suspend fun logout(): Result<Unit> = error("unexpected logout")
}

internal object NoPassword : AccountPassword {
    override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> = error("unexpected change")
    override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> = error("unexpected code")
    override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> = error("unexpected reset")
}
