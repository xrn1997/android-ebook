package com.ebook.login.mvvm.viewmodel

import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.User
import com.ebook.api.service.user.AccountSignIn
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.testing.ViewModelRule
import com.ebook.login.repository.UserRepository
import com.xrn1997.common.di.TokenHolder
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val sessions by lazy { AndroidUserSessionManager(ApplicationProvider.getApplicationContext(), TokenHolder()) }

    @Test
    fun `重复点击只登录一次，保存会话后只通知一次成功`() = runTest {
        var attempts = 0
        val vm = loginModel {
            attempts++
            Result.success(LoginDTO(user = User(id = 1L, username = "u"), token = "t", refreshToken = "r"))
        }
        val effects = record(vm.uiEffect)
        repeat(2) { vm.dispatch(LoginIntent.Login("a@b.com", "pwd")) }
        advanceUntilIdle()

        assertEquals(1, attempts)
        assertEquals(1L, sessions.currentUser.value?.userId)
        assertEquals(listOf(LoginEffect.SignedIn), effects)
    }

    @Test
    fun `登录成功响应缺少有效身份或凭据时仅提示失败，可以重试`() = runTest {
        val complete = LoginDTO(user = User(id = 42), token = "access", refreshToken = "refresh")
        val replies = listOf(
            complete.copy(token = null),
            complete.copy(user = null),
            complete.copy(user = User(id = 0)),
            complete.copy(token = " "),
            complete.copy(refreshToken = ""),
        )
        var reply = complete
        val vm = loginModel { Result.success(reply) }
        val effects = record(vm.uiEffect)
        replies.forEachIndexed { index, incomplete ->
            reply = incomplete
            vm.dispatch(LoginIntent.Login("a@b.com", "pwd"))
            advanceUntilIdle()
            assertNull(sessions.currentUser.value)
            assertEquals(index + 1, effects.size)
            assertTrue(effects.last() is LoginEffect.ShowToast)
        }
    }

    @Test
    fun `会话过期不再提示也不建立登录态`() = runTest {
        val vm = loginModel { Result.failure(CoroutineAdapter.SessionExpiredException("A0230")) }
        val effects = record(vm.uiEffect)
        vm.dispatch(LoginIntent.Login("a@b.com", "pwd"))
        advanceUntilIdle()
        assertTrue(effects.isEmpty())
        assertNull(sessions.currentUser.value)
    }

    private fun loginModel(reply: () -> Result<LoginDTO>): LoginViewModel {
        val account = object : AccountSignIn by NoSignIn {
            override suspend fun login(request: LoginRequest) = reply()
        }
        return LoginViewModel(UserRepository(account, NoPassword), sessions).also(viewModels::track)
    }
}
