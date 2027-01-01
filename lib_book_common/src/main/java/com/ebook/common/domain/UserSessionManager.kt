package com.ebook.common.domain

import com.ebook.api.auth.SessionVersion
import kotlinx.coroutines.flow.StateFlow

interface SessionReader {
    val currentUser: StateFlow<SignedInUser?>
}

interface ProfileEditor : SessionReader {
    fun updateProfile(expected: SignedInUser, nickname: String? = null, avatar: String? = null): Boolean
}

interface UserSessionManager : SessionReader {
    val version: SessionVersion

    suspend fun saveSession(session: UserSession, expected: SessionVersion = version): Boolean

    /** 换址和启动补清需要知道同步写盘是否成功，失败时保留补清标记。 */
    fun clearSession(): Boolean

    /** 只结束发起操作的那次登录。中途轮换凭据仍可结束，重新登录则返回 false。 */
    suspend fun endSession(expected: SessionVersion = version): Boolean
}

/** 宿主只领取提示，会话清理不依赖页面生命周期。 */
interface SessionExpiry {
    sealed class Notice {
        class Expired : Notice()
        class CredentialsNotSaved : Notice()
    }

    val pending: StateFlow<Notice?>
    fun consume(notice: Notice): Boolean
}
