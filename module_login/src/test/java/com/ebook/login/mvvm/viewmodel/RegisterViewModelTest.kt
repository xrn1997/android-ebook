package com.ebook.login.mvvm.viewmodel

import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.service.user.AccountSignIn
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.testing.ViewModelRule
import com.ebook.login.repository.UserRepository
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RegisterViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val submit = RegisterIntent.Register("a@b.com", "123456", "pwd", "pwd")

    @Test
    fun `两次密码不符不提交 修正后注册一次并回填登录邮箱`() = runTest {
        var calls = 0
        val account = object : AccountSignIn by NoSignIn {
            override suspend fun register(request: RegisterRequest): Result<Unit> {
                calls++
                return Result.success(Unit)
            }
        }
        val vm = RegisterViewModel(UserRepository(account, NoPassword)).also(viewModels::track)
        val effects = record(vm.uiEffect)
        vm.dispatch(submit.copy(secondPwd = "different"))
        advanceUntilIdle()
        assertEquals(0, calls)
        assertTrue(effects.single() is RegisterEffect.ShowToast)

        repeat(2) { vm.dispatch(submit) }
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(submit.email, effects.filterIsInstance<RegisterEffect.NavigateToLogin>().single().email)
        assertTrue(effects.contains(RegisterEffect.Finish))
    }

    @Test
    fun `连点只发一次验证码 失败可以立即重试 成功后要等六十秒`() = runTest {
        var calls = 0
        val account = object : AccountSignIn by NoSignIn {
            override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> {
                calls++
                return if (calls == 1) Result.failure(IllegalStateException("offline")) else Result.success(Unit)
            }
        }
        val vm = RegisterViewModel(UserRepository(account, NoPassword)).also(viewModels::track)
        val send = RegisterIntent.SendCode(submit.email)
        repeat(2) { vm.dispatch(send) }
        runCurrent()
        assertEquals(1, calls)
        vm.dispatch(send)
        runCurrent()
        assertEquals(2, calls)
        advanceTimeBy(59_999)
        vm.dispatch(send)
        runCurrent()
        assertEquals(2, calls)
        advanceTimeBy(1)
        runCurrent()
        vm.dispatch(send)
        advanceUntilIdle()
        assertEquals(3, calls)
    }

    @Test
    fun `注册遇到会话过期不再提示或跳转`() = runTest {
        val account = object : AccountSignIn by NoSignIn {
            override suspend fun register(request: RegisterRequest): Result<Unit> =
                Result.failure(CoroutineAdapter.SessionExpiredException("A0230"))
        }
        val vm = RegisterViewModel(UserRepository(account, NoPassword)).also(viewModels::track)
        val effects = record(vm.uiEffect)
        vm.dispatch(submit)
        advanceUntilIdle()
        assertTrue(effects.isEmpty())
    }
}
