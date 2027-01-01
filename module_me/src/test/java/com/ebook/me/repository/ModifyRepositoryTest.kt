package com.ebook.me.repository

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.entity.User
import com.ebook.api.service.user.AccountProfile
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.UserSession
import com.xrn1997.common.di.TokenHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModifyRepositoryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val user = UserSession(7, "甲", "甲", "old", "token")

    @Test
    fun `头像上传后切换账号不能继续修改新用户资料`() = runBlocking {
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        sessions.saveSession(user)
        val file = app.cacheDir.resolve("portrait.jpg").apply { writeBytes(byteArrayOf(12, 34)) }
        val calls = mutableListOf<String>()
        val api = object : AccountProfile {
            override suspend fun uploadAvatar(bytes: ByteArray, fileName: String): Result<String> {
                calls += "upload"
                sessions.saveSession(UserSession(8, "乙", "乙", "other", "replacement"))
                return Result.success("avatar")
            }

            override suspend fun updateMe(request: UpdateUserRequest): Result<User> {
                calls += "update"
                return Result.failure(AssertionError("不应修改新用户"))
            }
        }
        val owner = checkNotNull(sessions.currentUser.value)
        val result = runCatching {
            ModifyRepository(app, api, sessions).modifyProfilePhoto(owner, Uri.fromFile(file))
        }
        assertEquals(listOf("upload"), calls)
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals("other", sessions.currentUser.value?.profile?.value?.avatar)
    }
}
