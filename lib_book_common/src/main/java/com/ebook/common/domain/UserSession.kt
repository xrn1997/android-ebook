package com.ebook.common.domain

import com.ebook.api.auth.SessionVersion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 登录返回值只用于建立会话，页面订阅的 [SignedInUser] 不携带凭据。 */
data class UserSession(
    val userId: Long,
    val username: String,
    val nickname: String,
    val avatar: String,
    val token: String,
    val refreshToken: String = "",
) {
    override fun toString() = "UserSession(userId=$userId)"
}

data class UserProfile(val nickname: String, val avatar: String)

/** 每次登录独立。轮换令牌或修改资料不会改变这次登录的身份。 */
class SignedInUser(
    val userId: Long,
    val username: String,
    nickname: String,
    avatar: String,
    val session: SessionVersion = SessionVersion(),
) {
    private val mutableProfile = MutableStateFlow(UserProfile(nickname, avatar))
    val profile = mutableProfile.asStateFlow()

    internal fun update(profile: UserProfile) {
        mutableProfile.value = profile
    }
}
