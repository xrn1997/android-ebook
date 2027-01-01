package com.ebook.api.service.user

import com.ebook.api.entity.LoginRequest
import com.ebook.api.entity.ModifyPwdRequest
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.entity.RegisterRequest
import com.ebook.api.entity.ResetPasswordRequest
import com.ebook.api.entity.SendCodeRequest
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.mockAssets
import com.ebook.api.testfixture.apiAdapter
import com.ebook.api.utils.CoroutineAdapter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MockUserNetworkTest {
    private val source = MockUserNetwork(mockAssets(), apiAdapter())

    @Test
    fun `登录后保留身份，修改昵称不覆盖其他字段，刷新可取得新凭据`() = runTest {
        val login = source.login(LoginRequest("reader@example.com", "pw")).getOrThrow()
        val user = requireNotNull(login.user)
        assertTrue(user.id > 0 && !login.token.isNullOrBlank())
        val updated = source.updateMe(UpdateUserRequest(nickname = "新昵称")).getOrThrow()
        assertEquals(user.copy(nickname = "新昵称"), updated)
        val refreshed = source.refresh(RefreshTokenRequest(requireNotNull(login.refreshToken)))
        assertTrue(refreshed is TokenRefresh.Rotated && refreshed.accessToken.isNotBlank())
    }

    @Test
    fun `发码、注册、改密、重置和退出接受无载荷的成功回执`() = runTest {
        val email = "reader@example.com"
        source.sendRegisterCode(SendCodeRequest(email)).getOrThrow()
        source.register(RegisterRequest(email, "123456", "pw")).getOrThrow()
        source.modifyPwd(ModifyPwdRequest("pw", "next")).getOrThrow()
        source.sendForgotPasswordCode(SendCodeRequest(email)).getOrThrow()
        source.resetPassword(ResetPasswordRequest(email, "123456", "pw")).getOrThrow()
        source.logout().getOrThrow()
    }

    @Test
    fun `输入 fail 在登录、改密、头像和刷新接口均可演练服务端拒绝`() = runTest {
        val results = listOf(
            source.login(LoginRequest("fail", "pw")),
            source.modifyPwd(ModifyPwdRequest("old", "fail")),
            source.uploadAvatar(ByteArray(3), "fail"),
        )
        for (result in results) {
            val failure = result.exceptionOrNull() as CoroutineAdapter.ApiException
            assertEquals("A0001", failure.code)
            assertTrue(failure.message.isNotBlank())
        }
        val refresh = source.refresh(RefreshTokenRequest("fail"))
        assertTrue(refresh is TokenRefresh.Rejected && refresh.code == "A0230")
    }
}
