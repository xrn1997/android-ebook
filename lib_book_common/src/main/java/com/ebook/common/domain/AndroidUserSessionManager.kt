package com.ebook.common.domain

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.auth.SessionVersion
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.service.user.TokenRefresh
import com.xrn1997.common.di.TokenHolder
import com.xrn1997.common.util.Logger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** 登录、退出和条件轮换都在同一临界区提交，网络请求在临界区外进行。 */
@Singleton
class AndroidUserSessionManager @Inject constructor(
    application: Application,
    private val tokenHolder: TokenHolder,
) : UserSessionManager, SessionExpiry, ProfileEditor {
    @get:Synchronized
    override var version = SessionVersion()
        private set

    private val notice = MutableStateFlow<SessionExpiry.Notice?>(null)
    override val pending = notice.asStateFlow()

    override fun consume(notice: SessionExpiry.Notice): Boolean =
        this.notice.compareAndSet(notice, null)

    private val sp by lazy {
        application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val legacy by lazy { application.getSharedPreferences("spUtils", Context.MODE_PRIVATE) }

    private val _currentUser = MutableStateFlow(loadSessionFromSp())
    override val currentUser: StateFlow<SignedInUser?> = _currentUser.asStateFlow()

    init {
        tokenHolder.clear()
        // 安全债清理（一次性、幂等）：旧版本会把明文密码落盘到两处 SP，
        // 密码改为彻底不落盘后，升级设备上遗留的旧键在此抹除（见 ADR-0008）
        sp.edit {
            remove(LEGACY_KEY_PASSWORD)
            remove("token")
        }
        if (legacy.contains("sp_password")) legacy.edit { remove("sp_password") }
    }

    @Synchronized
    internal fun refreshTokenFor(expected: SessionVersion): String? =
        if (expected === version && currentUser.value != null) sp.getString(KEY_REFRESH_TOKEN, null) else null

    @Synchronized
    internal fun prepareRefresh(expected: SessionVersion, supportsRecovery: Boolean): RefreshTokenRequest? {
        val token = refreshTokenFor(expected)?.takeIf { it.isNotBlank() } ?: return null
        // 本轮已与服务端协商过，代理偶尔漏传能力头也不能改发裸旧凭证。
        sp.getString(KEY_RECOVERY_VERIFIER, null)?.let {
            return RefreshTokenRequest(token, recoveryVerifier = it)
        }
        if (!supportsRecovery) return RefreshTokenRequest(token)

        val encoder = Base64.getUrlEncoder().withoutPadding()
        val verifier = encoder.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
        val editor = sp.edit().putString(KEY_RECOVERY_VERIFIER, verifier)
        if (!editor.commit()) {
            sp.edit { remove(KEY_RECOVERY_VERIFIER) } // 写盘失败时，内存可能已更新。
            throw RefreshUnavailableException()
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        return RefreshTokenRequest(token, recoveryChallenge = encoder.encodeToString(digest))
    }

    override suspend fun saveSession(session: UserSession, expected: SessionVersion): Boolean =
        synchronized(this) {
            if (!expected.sameSession(version)) return@synchronized false
            version = SessionVersion()
            notice.value = null
            sp.edit {
                putBoolean(KEY_IS_LOGGED_IN, true)
                putBoolean(KEY_PROFILE_CURRENT, true)
                putString(KEY_REFRESH_TOKEN, session.refreshToken)
                remove(KEY_RECOVERY_VERIFIER)
                putString(KEY_USER_ID, session.userId.toString())
                putString(KEY_USERNAME, session.username)
                putString(KEY_NICKNAME, session.nickname)
                putString(KEY_AVATAR, session.avatar)
            }
            legacy.edit { removeLegacyProfile() }
            tokenHolder.setToken(session.token)
            _currentUser.value = SignedInUser(session.userId, session.username, session.nickname, session.avatar, version)
            true
        }

    @Synchronized
    override fun updateProfile(expected: SignedInUser, nickname: String?, avatar: String?): Boolean {
        if (expected !== _currentUser.value) return false
        val old = expected.profile.value
        val next = UserProfile(nickname ?: old.nickname, avatar ?: old.avatar)
        sp.edit {
            putBoolean(KEY_PROFILE_CURRENT, true)
            putString(KEY_NICKNAME, next.nickname)
            putString(KEY_AVATAR, next.avatar)
        }
        expected.update(next)
        return true
    }

    @Synchronized
    internal fun recordRefreshFailure(expected: SessionVersion) {
        if (version === expected) version = expected.afterRefreshFailure()
    }

    @Synchronized
    internal fun rotateIfCurrent(expected: SessionVersion, credentials: TokenRefresh.Rotated): Boolean {
        if (version !== expected) return false
        if (_currentUser.value == null) return false
        // 服务端已轮换，只补写本地凭证。两次写入之间不能换号或退出。
        if (persistRotation(credentials.refreshToken)) {
            notice.value = null
        } else {
            Logger.w(TAG, "续期凭证未能落盘")
            notice.value = SessionExpiry.Notice.CredentialsNotSaved()
        }
        tokenHolder.setToken(credentials.accessToken)
        version = expected.rotated()
        return true
    }

    private fun persistRotation(refreshToken: String?): Boolean {
        repeat(2) {
            val editor = sp.edit().remove(KEY_RECOVERY_VERIFIER)
            if (!refreshToken.isNullOrBlank()) editor.putString(KEY_REFRESH_TOKEN, refreshToken)
            if (editor.commit()) return true
        }
        return false
    }

    @Synchronized
    override fun clearSession(): Boolean {
        version = SessionVersion()
        notice.value = null
        tokenHolder.clear()
        _currentUser.value = null
        val sessionFlushed = sp.edit().clear().commit()
        val compatFlushed = legacy.edit().removeLegacyProfile().commit()
        return sessionFlushed && compatFlushed
    }

    override suspend fun endSession(expected: SessionVersion) = finish(expected, expired = false)

    internal suspend fun expireIfCurrent(expected: SessionVersion) = finish(expected, expired = true)

    private suspend fun finish(expected: SessionVersion, expired: Boolean): Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(this@AndroidUserSessionManager) {
                if (!version.sameSession(expected) || (expired && (version !== expected || _currentUser.value == null))) {
                    return@synchronized false
                }
                if (!clearSession()) Logger.w(TAG, "会话清理未落盘，旧 refresh token 可能残留")
                if (expired) notice.value = SessionExpiry.Notice.Expired()
                true
            }
        }

    private fun SharedPreferences.Editor.removeLegacyProfile(): SharedPreferences.Editor =
        remove("sp_is_login").remove("sp_username").remove("sp_nickname")
            .remove("sp_user_id").remove("sp_image").remove("sp_password")

    private fun loadSessionFromSp(): SignedInUser? {
        if (!sp.getBoolean(KEY_IS_LOGGED_IN, false)) return null

        val id = sp.getString(KEY_USER_ID, null)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        // 旧版编辑资料只更新兼容文件。只接受同一用户的值。
        val fromLegacy = !sp.getBoolean(KEY_PROFILE_CURRENT, false) &&
            legacy.getLong("sp_user_id", -1L) == id
        fun field(key: String, oldKey: String): String {
            val saved = sp.getString(key, "").orEmpty()
            return if (fromLegacy) legacy.getString(oldKey, saved).orEmpty() else saved
        }
        return SignedInUser(
            userId = id,
            username = sp.getString(KEY_USERNAME, "").orEmpty(),
            nickname = field(KEY_NICKNAME, "sp_nickname"),
            avatar = field(KEY_AVATAR, "sp_image"),
            session = version,
        )
    }

    companion object {
        private const val TAG = "AndroidUserSessionManager"
        private const val PREFS_NAME = "user_session"
        private const val KEY_IS_LOGGED_IN = "is_logged_in"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_RECOVERY_VERIFIER = "refresh_recovery_verifier"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_NICKNAME = "nickname"
        private const val KEY_AVATAR = "avatar"

        // 旧版遗留键（明文密码），仅启动清理用，不得再写入；常量已删，故用字面量钉死
        private const val LEGACY_KEY_PASSWORD = "password"
        private const val KEY_PROFILE_CURRENT = "profile_in_session"
    }
}
