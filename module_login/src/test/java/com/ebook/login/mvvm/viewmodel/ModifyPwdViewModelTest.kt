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
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [ModifyPwdViewModel] 的改密收尾测试：服务端改密成功后本机会话必须被清，
 * 且提示先于去登录/关页下发。
 */
class ModifyPwdViewModelTest {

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
    fun `改密成功先弹提示再清会话并回登录页`() = runTest(mainDispatcher) {
        val sessionManager = RecordingSessionManager()
        val viewModel = ModifyPwdViewModel(
            userRepository = UserRepository(signIn(), password()),
            userSessionManager = sessionManager,
        )
        val effects = mutableListOf<ModifyPwdEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(ModifyPwdIntent.Modify("old", "new", "new"))
        advanceUntilIdle()

        assertTrue("改密成功必须清本机会话（服务端已作废全部 token）", sessionManager.endSessionCalled)
        assertEquals(
            listOf(
                ModifyPwdEffect.ShowToast(UiText.Res(R.string.modify_success)),
                ModifyPwdEffect.NavigateToLogin(email = null),
                ModifyPwdEffect.Finish,
            ),
            effects,
        )
    }

    @Test
    fun `改密遇到 A0230 时不弹提示也不清本机会话`() = runTest(mainDispatcher) {
        val sessionManager = RecordingSessionManager()
        val viewModel = ModifyPwdViewModel(
            userRepository = UserRepository(
                accountSignIn = signIn(),
                accountPassword = password(
                    modifyResult = Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
                ),
            ),
            userSessionManager = sessionManager,
        )
        val effects = mutableListOf<ModifyPwdEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(ModifyPwdIntent.Modify("old", "new", "new"))
        advanceUntilIdle()

        assertTrue("A0230 已由网络层全局提示，本页不得再次提示", effects.isEmpty())
        assertFalse("会话过期失败路径不得额外清会话", sessionManager.endSessionCalled)
    }

    @Test
    fun `重置密码遇到 A0230 时不弹提示也不清本机会话`() = runTest(mainDispatcher) {
        val sessionManager = RecordingSessionManager()
        val viewModel = ModifyPwdViewModel(
            userRepository = UserRepository(
                accountSignIn = signIn(),
                accountPassword = password(
                    resetResult = Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
                ),
            ),
            userSessionManager = sessionManager,
        )
        val effects = mutableListOf<ModifyPwdEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(ModifyPwdIntent.Reset("a@b.com", "123456", "new", "new"))
        advanceUntilIdle()

        assertTrue("A0230 已由网络层全局提示，本页不得再次提示", effects.isEmpty())
        assertFalse("会话过期失败路径不得额外清会话", sessionManager.endSessionCalled)
    }

    @Test
    fun `发送忘记密码验证码遇到 A0230 时不弹提示`() = runTest(mainDispatcher) {
        val viewModel = ModifyPwdViewModel(
            userRepository = UserRepository(
                accountSignIn = signIn(),
                accountPassword = password(
                    sendForgotResult =
                        Result.failure(CoroutineAdapter.SessionExpiredException("A0230")),
                ),
            ),
            userSessionManager = RecordingSessionManager(),
        )
        val effects = mutableListOf<ModifyPwdEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiEffect.collect { effects += it }
        }

        viewModel.dispatch(ModifyPwdIntent.SendForgotCode("a@b.com"))
        advanceUntilIdle()

        assertTrue("A0230 已由网络层全局提示，发码失败不得再次提示", effects.isEmpty())
    }

    private fun signIn(): AccountSignIn = object : AccountSignIn {
        override suspend fun login(request: LoginRequest): Result<LoginDTO> =
            Result.failure(UnsupportedOperationException("登录不属于改密用例"))

        override suspend fun sendRegisterCode(request: SendCodeRequest): Result<Unit> =
            Result.success(Unit)

        override suspend fun register(request: RegisterRequest): Result<Unit> = Result.success(Unit)

        override suspend fun logout(): Result<Unit> = Result.success(Unit)
    }

    private fun password(
        modifyResult: Result<Unit> = Result.success(Unit),
        sendForgotResult: Result<Unit> = Result.success(Unit),
        resetResult: Result<Unit> = Result.success(Unit),
    ): AccountPassword = object : AccountPassword {
        override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> = modifyResult
        override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> =
            sendForgotResult
        override suspend fun resetPassword(request: ResetPasswordRequest): Result<Unit> =
            resetResult
    }
}

/** 只观测改密后的清会话出口 */
private class RecordingSessionManager : UserSessionManager {
    override val isLoggedIn: StateFlow<Boolean> = MutableStateFlow(true)
    override val currentUser: StateFlow<UserSession?> = MutableStateFlow(null)
    var endSessionCalled = false
        private set

    override suspend fun saveSession(session: UserSession, refreshToken: String) = unsupported()
    override suspend fun rotateCredentials(accessToken: String, refreshToken: String) = unsupported()
    override fun clearSession(): Boolean = unsupported()
    override suspend fun endSession() {
        endSessionCalled = true
    }

    override fun getRefreshToken(): String? = unsupported()

    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("RecordingSessionManager 不该被本组用例触达")
}
