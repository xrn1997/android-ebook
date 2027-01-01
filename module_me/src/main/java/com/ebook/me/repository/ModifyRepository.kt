package com.ebook.me.repository

import android.app.Application
import android.net.Uri
import com.ebook.api.entity.UpdateUserRequest
import com.ebook.api.service.user.AccountProfile
import com.ebook.common.domain.ProfileEditor
import com.ebook.common.domain.SignedInUser
import com.xrn1997.common.util.FileUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

internal class AvatarTooLargeException : IOException()

@Singleton
class ModifyRepository @Inject constructor(
    private val application: Application,
    private val accountProfile: AccountProfile,
    private val profiles: ProfileEditor,
) {
    suspend fun modifyNickname(owner: SignedInUser, nickname: String) =
        edit(owner) { UpdateUserRequest(nickname = nickname) }

    suspend fun modifyProfilePhoto(owner: SignedInUser, uri: Uri) =
        edit(owner) {
            val bytes = withContext(Dispatchers.IO) {
                val stream = application.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
                stream.source().buffer().use { input ->
                    if (input.request(MAX_AVATAR_BYTES + 1)) throw AvatarTooLargeException()
                    input.readByteArray()
                }
            }
            checkOwner(owner)
            val url = accountProfile.uploadAvatar(bytes, FileUtil.generateFileName("jpg")).getOrThrow()
            UpdateUserRequest(avatar = url)
        }

    private suspend fun edit(
        owner: SignedInUser,
        prepare: suspend () -> UpdateUserRequest,
    ): Result<Unit> = withContext(owner.session) {
        try {
            checkOwner(owner)
            val request = prepare()
            checkOwner(owner)
            accountProfile.updateMe(request).getOrThrow()
            currentCoroutineContext().ensureActive()
            if (!profiles.updateProfile(owner, request.nickname, request.avatar)) throw CancellationException()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun checkOwner(owner: SignedInUser) {
        currentCoroutineContext().ensureActive()
        if (profiles.currentUser.value !== owner) throw CancellationException()
    }

    private companion object {
        const val MAX_AVATAR_BYTES = 5L * 1024 * 1024
    }
}
