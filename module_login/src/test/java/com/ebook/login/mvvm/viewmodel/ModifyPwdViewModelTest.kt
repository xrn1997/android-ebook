package com.ebook.login.mvvm.viewmodel

import com.ebook.api.auth.SessionVersion
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.service.user.AccountPassword
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.domain.SignedInUser
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.testing.ViewModelRule
import com.ebook.login.repository.UserRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ModifyPwdViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val sessions = RecordingSessionManager()
    private val modify = ModifyPwdIntent.Modify("old", "new", "new")

    private fun model(password: AccountPassword = NoPassword) =
        ModifyPwdViewModel(UserRepository(NoSignIn, password), sessions).also(viewModels::track)

    @Test
    fun `重复提交只改密一次 成功后退出并回到登录页`() = runTest {
        var attempts = 0
        val vm = model(object : AccountPassword by NoPassword {
            override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> {
                attempts++
                return Result.success(Unit)
            }
        })
        val effects = record(vm.uiEffect)
        repeat(2) { vm.dispatch(modify) }
        advanceUntilIdle()
        assertEquals(1, attempts)
        assertTrue(sessions.endSessionCalled)
        assertTrue(effects.contains(ModifyPwdEffect.NavigateToLogin()))
        assertTrue(effects.contains(ModifyPwdEffect.Finish))
    }

    @Test
    fun `同一账号重新登录后旧表单不能提交密码或退出新会话`() = runTest {
        val vm = model()
        val effects = record(vm.uiEffect)
        sessions.loginAgain()
        vm.dispatch(modify)
        advanceUntilIdle()
        assertFalse(sessions.endSessionCalled)
        assertTrue(effects.contains(ModifyPwdEffect.Finish))
    }

    @Test
    fun `找回密码只发一封邮件 重置后带邮箱返回登录且不清当前会话`() = runTest {
        var sent = 0
        val vm = model(object : AccountPassword by NoPassword {
            override suspend fun sendForgotPasswordCode(request: SendCodeRequest): Result<Unit> {
                sent++
                return Result.success(Unit)
            }
            override suspend fun resetPassword(request: ResetPasswordRequest) = Result.success(Unit)
        })
        val effects = record(vm.uiEffect)
        val email = "a@b.com"
        repeat(2) { vm.dispatch(ModifyPwdIntent.SendForgotCode(email)) }
        runCurrent()
        assertEquals(1, sent)
        assertTrue(vm.uiState.value.codeCountdown > 0)
        vm.dispatch(ModifyPwdIntent.Reset(email, "123456", "new", "new"))
        advanceUntilIdle()
        assertTrue(effects.contains(ModifyPwdEffect.NavigateToLogin(email)))
        assertFalse(sessions.endSessionCalled)
    }

    @Test
    fun `改密遇到会话过期不重复处理`() = runTest {
        val vm = model(object : AccountPassword by NoPassword {
            override suspend fun modifyPwd(request: ModifyPwdRequest): Result<Unit> =
                Result.failure(CoroutineAdapter.SessionExpiredException("A0230"))
        })
        val effects = record(vm.uiEffect)
        vm.dispatch(modify)
        advanceUntilIdle()
        assertTrue(effects.isEmpty())
        assertFalse(sessions.endSessionCalled)
    }
}

private class RecordingSessionManager : UserSessionManager {
    override var version = SessionVersion()
        private set
    override val currentUser = MutableStateFlow<SignedInUser?>(SignedInUser(7, "user", "", "", version))

    fun loginAgain() {
        version = SessionVersion()
        currentUser.value = SignedInUser(7, "user", "", "", version)
    }

    var endSessionCalled = false
        private set

    override suspend fun saveSession(session: UserSession, expected: SessionVersion): Boolean = unsupported()
    override fun clearSession(): Boolean = unsupported()
    override suspend fun endSession(expected: SessionVersion): Boolean {
        check(expected.sameSession(version))
        endSessionCalled = true
        return true
    }

    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("RecordingSessionManager 不该被本组用例触达")
}
