package com.ebook.login.mvvm.viewmodel

import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.service.user.AccountPassword
import com.ebook.api.service.user.AccountSignIn
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.login.R
import com.ebook.login.repository.UserRepository
import com.xrn1997.common.mvi.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RegisterViewModel] 的副作用编排测试：注册成功仍按 **提示 → 去登录 → 关页** 下发，
 * 客户端校验失败只发一条提示、不触达仓库。
 */
class RegisterViewModelTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `注册成功按序发出提示、去登录与关页`() = runTest(mainDispatcher) {
        val viewModel = RegisterViewModel(UserRepository(signIn(), password()))
        val effects = mutableListOf<RegisterEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(RegisterIntent.Register("a@b.com", "123456", "pwd", "pwd"))
        advanceUntilIdle()

        assertEquals(
            listOf(
                RegisterEffect.ShowToast(UiText.Res(R.string.register_success)),
                RegisterEffect.NavigateToLogin("a@b.com"),
                RegisterEffect.Finish,
            ),
            effects,
        )
    }

    @Test
    fun `两次密码不一致时只发提示，不触达注册接口`() = runTest(mainDispatcher) {
        var registerCalls = 0
        val viewModel = RegisterViewModel(
            UserRepository(
                accountSignIn = signIn(onRegister = { registerCalls++ }),
                accountPassword = password(),
            ),
        )
        val effects = mutableListOf<RegisterEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(RegisterIntent.Register("a@b.com", "123456", "pwd1", "pwd2"))
        advanceUntilIdle()

        assertEquals(
            "校验失败只弹「两次密码不一致」，不发起请求",
            listOf(RegisterEffect.ShowToast(UiText.Res(R.string.pwd_mismatch))),
            effects,
        )
        assertEquals("本地校验失败不得触达注册接口", 0, registerCalls)
    }

    @Test
    fun `注册接口返回 A0230 时由全局处置，本页不弹提示`() = runTest(mainDispatcher) {
        val viewModel = RegisterViewModel(
            UserRepository(
                accountSignIn = signIn(
                    registerResult = Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
                ),
                accountPassword = password(),
            ),
        )
        val effects = mutableListOf<RegisterEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(RegisterIntent.Register("a@b.com", "123456", "pwd", "pwd"))
        advanceUntilIdle()

        assertTrue("A0230 已由网络层全局提示，注册页不得再次提示", effects.isEmpty())
    }

    @Test
    fun `发送注册验证码遇到 A0230 时不弹提示`() = runTest(mainDispatcher) {
        val viewModel = RegisterViewModel(
            UserRepository(
                accountSignIn = signIn(
                    sendCodeResult = Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
                ),
                accountPassword = password(),
            ),
        )
        val effects = mutableListOf<RegisterEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(RegisterIntent.SendCode("a@b.com"))
        advanceUntilIdle()

        assertTrue("A0230 已由网络层全局提示，发码失败不得再次提示", effects.isEmpty())
    }

    private fun signIn(
        onRegister: () -> Unit = {},
        registerResult: Result<Unit> = Result.success(Unit),
        sendCodeResult: Result<Unit> = Result.success(Unit),
    ): AccountSignIn = object : AccountSignIn {
        override suspend fun login(request: LoginRequest): Result<LoginDTO> =
            Result.failure(UnsupportedOperationException("登录不属于注册用例"))

        override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> =
            sendCodeResult

        override suspend fun register(request: RegisterRequest): Result<Unit> {
            onRegister()
            return registerResult
        }

        override suspend fun logout(): Result<Unit> = Result.success(Unit)
    }

    private fun password(): AccountPassword = object : AccountPassword {
        override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> = Result.success(Unit)
        override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> =
            Result.success(Unit)
        override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> =
            Result.success(Unit)
    }
}
