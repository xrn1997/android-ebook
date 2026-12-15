package com.ebook.login.mvvm.viewmodel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.entity.User
import com.ebook.api.service.user.AccountPassword
import com.ebook.api.service.user.AccountSignIn
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.ProfileRepository
import com.ebook.common.util.SPUtil
import com.ebook.login.R
import com.ebook.login.repository.UserRepository
import com.xrn1997.common.mvi.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [LoginViewModel] 的副作用编排测试。
 *
 * 锁的是页面依赖的两条事实：
 * - 成功链按 **提示 → 回跳 → 关页** 的顺序下发（顺序错了页面会在 Toast 消费前销毁）；
 * - A0230 会话过期由网络层全局处置，本页**不得**再弹一次（`reportFailure` 静默）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginViewModelTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        // ProfileRepository 构造与登录成功回写都走 SPUtil，必须有可用的 Application 上下文
        SPUtil.init(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `登录成功按序发出提示、回跳与关页`() = runTest(mainDispatcher) {
        val viewModel = viewModelWith(
            loginResult = Result.success(
                LoginDTO(user = User(id = 1L, username = "u"), token = "t", refreshToken = "r"),
            ),
        )
        val effects = mutableListOf<LoginEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(LoginIntent.Login("a@b.com", "pwd", bundle = null))
        advanceUntilIdle()

        assertEquals(
            listOf(
                LoginEffect.ShowToast(UiText.Res(R.string.login_success)),
                LoginEffect.NavigateToTarget(interceptPath = null),
                LoginEffect.Finish,
            ),
            effects,
        )
    }

    @Test
    fun `A0230 会话过期由全局处置，本页不弹提示`() = runTest(mainDispatcher) {
        val viewModel = viewModelWith(
            loginResult = Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
        )
        val effects = mutableListOf<LoginEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(LoginIntent.Login("a@b.com", "pwd", bundle = null))
        advanceUntilIdle()

        assertTrue("会话过期已经全局提示过，本页再弹就是同一件事响两遍：$effects", effects.isEmpty())
    }

    private fun viewModelWith(loginResult: Result<LoginDTO>): LoginViewModel {
        val signIn = object : AccountSignIn {
            override suspend fun login(request: LoginRequest): Result<LoginDTO> = loginResult
            override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> =
                Result.success(Unit)
            override suspend fun register(request: RegisterRequest): Result<Unit> =
                Result.success(Unit)
            override suspend fun logout(): Result<Unit> = Result.success(Unit)
        }
        val password = object : AccountPassword {
            override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> =
                Result.success(Unit)
            override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> =
                Result.success(Unit)
            override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> =
                Result.success(Unit)
        }
        return LoginViewModel(
            userRepository = UserRepository(signIn, password),
            profileRepository = ProfileRepository(),
            userSessionManager = RecordingUserSessionManager(),
        )
    }
}

/** 只记录登录会话；其余出口在登录 VM 用例里不该被触达 */
private class RecordingUserSessionManager : UserSessionManager {
    override val isLoggedIn: StateFlow<Boolean> = MutableStateFlow(false)
    override val currentUser: StateFlow<UserSession?> = MutableStateFlow(null)
    var savedSession: UserSession? = null
        private set

    override suspend fun saveSession(session: UserSession, refreshToken: String) {
        savedSession = session
    }

    override suspend fun rotateCredentials(accessToken: String, refreshToken: String) = unsupported()
    override fun clearSession(): Boolean = unsupported()
    override suspend fun endSession() = unsupported()
    override fun getRefreshToken(): String? = unsupported()

    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("RecordingUserSessionManager 不该被本组用例触达")
}