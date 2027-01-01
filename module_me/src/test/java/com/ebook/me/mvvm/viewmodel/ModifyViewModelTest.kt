package com.ebook.me.mvvm.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.entity.User
import com.ebook.api.service.user.AccountProfile
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.UserSession
import com.ebook.common.testing.ViewModelRule
import com.ebook.me.repository.ModifyRepository
import com.xrn1997.common.di.TokenHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModifyViewModelTest {
    @get:Rule val viewModels = ViewModelRule()

    @Test
    fun `昵称提交尚未返回时忽略重复提交，最终显示首次提交的昵称`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        sessions.saveSession(UserSession(7, "读者", "旧名", "", "token"))
        val requests = mutableListOf<String?>()
        val sent = CompletableDeferred<Unit>()
        val response = CompletableDeferred<User>()
        val profile = object : AccountProfile {
            override suspend fun updateMe(request: UpdateUserRequest): Result<User> {
                requests += request.nickname
                sent.complete(Unit)
                return Result.success(response.await())
            }

            override suspend fun uploadAvatar(bytes: ByteArray, fileName: String): Result<String> =
                error("修改昵称不应上传头像")
        }
        val model = ModifyViewModel(ModifyRepository(app, profile, sessions), sessions)
            .also(viewModels::track)
        model.dispatch(ModifyIntent.UpdateNickname("新名"))
        sent.await()
        model.dispatch(ModifyIntent.UpdateNickname("重复提交"))
        response.complete(User(id = 7, nickname = "新名"))
        model.uiEffect.first { it == ModifyEffect.Finish }
        assertEquals(listOf("新名"), requests)
        assertEquals("新名", sessions.currentUser.value?.profile?.value?.nickname)
    }
}
