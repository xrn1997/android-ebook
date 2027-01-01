package debug

import com.ebook.api.entity.LoginRequest
import com.ebook.api.service.user.AccountSignIn
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.mapper.toUserSession
import javax.inject.Inject
import kotlinx.coroutines.withContext

/** 独立入口与集成 mock 共用登录回执，评论署名和书库授权依赖其中的用户编号。 */
class MockLogin @Inject constructor(
    private val account: AccountSignIn,
    private val sessions: UserSessionManager,
) {
    suspend fun signIn(): Boolean {
        val owner = sessions.version
        return withContext(owner) {
            val login = account.login(LoginRequest("test@example.com", "mock")).getOrNull()
                ?: return@withContext false
            sessions.saveSession(login.toUserSession(), owner)
        }
    }
}
