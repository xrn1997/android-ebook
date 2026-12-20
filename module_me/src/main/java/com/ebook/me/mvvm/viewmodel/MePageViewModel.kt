package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.ThemeMode
import com.ebook.common.domain.ThemeModeManager
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.ProfileRepository
import com.ebook.common.repository.ShelfRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.NoEffect
import com.xrn1997.common.mvi.NoIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 我的页 UI 状态（单一数据源）。
 *
 * 把头像/昵称的回退规则从 Composable 收敛到 ViewModel：
 * - 昵称以 [ProfileRepository]（登录/改昵称链路写入）为主，[com.ebook.common.domain.UserSession] 兜底，
 *   覆盖老数据只存在 user_session SP 文件、未同步到 spUtils 的迁移场景
 * - 头像同理；为空时 UI 回退默认头像
 */
data class MeUiState(
    /** 是否已登录 */
    val isLoggedIn: Boolean = false,
    /** 展示昵称，未登录或无数据时为空（UI 显示「未登录」占位） */
    val nickname: String = "",
    /** 登录账号名（头部副标题），未登录为空 */
    val username: String = "",
    /** 头像 URL，为空时 UI 回退默认头像 */
    val avatarUrl: String = "",
    val userId: Long = 0,
)

/**
 * 阅读概览统计（本地数据，与登录态无关）。
 *
 * @param shelfCount 书架藏书数
 * @param recentBookName 最近在读书名（按 finalDate 最新），书架为空时为 null
 */
data class ReadingStats(
    val shelfCount: Int = 0,
    val recentBookName: String? = null,
)

/** 我的页整体状态快照（个人信息 + 阅读概览 + 外观主题模式）。 */
data class MePageState(
    val meState: MeUiState = MeUiState(),
    val readingStats: ReadingStats = ReadingStats(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) : UiState

/**
 * 我的页（Compose）ViewModel。
 *
 * 页面经 TheRouter 的 ServiceProvider 暴露（非 Hilt 创建），无法直接 @Inject，
 * 因此把页面依赖（个人资料 + 登录态 + 书架数据 + 外观主题模式）收进 ViewModel 注入，页面经 hiltViewModel() 获取。
 */
@HiltViewModel
class MePageViewModel @Inject constructor(
    profileRepository: ProfileRepository,
    userSessionManager: UserSessionManager,
    bookShelfRepository: ShelfRepository,
    themeModeManager: ThemeModeManager,
) : MviViewModel<MePageState, NoIntent, NoEffect>(
    MePageState(themeMode = themeModeManager.themeMode.value)
) {

    init {
        viewModelScope.launch {
            combine(
                userSessionManager.isLoggedIn,
                userSessionManager.currentUser,
                profileRepository.nickname,
                profileRepository.pictureUrl,
            ) { isLoggedIn, user, nickname, pictureUrl ->
                MeUiState(
                    isLoggedIn = isLoggedIn,
                    nickname = nickname.ifEmpty { user?.nickname.orEmpty() },
                    username = user?.username.orEmpty(),
                    avatarUrl = pictureUrl.ifEmpty { user?.avatar.orEmpty() },
                    userId = if (isLoggedIn) user?.userId ?: 0L else 0L,
                )
            }.collect { me ->
                setState { copy(meState = me) }
            }
        }
        viewModelScope.launch {
            bookShelfRepository.observeBookShelf()
                .map { books ->
                    ReadingStats(
                        shelfCount = books.size,
                        recentBookName = books.firstOrNull()?.bookInfo?.name,
                    )
                }
                .collect { stats ->
                    setState { copy(readingStats = stats) }
                }
        }
        viewModelScope.launch {
            themeModeManager.themeMode.collect { mode ->
                setState { copy(themeMode = mode) }
            }
        }
    }

    override fun handleIntent(intent: NoIntent) = Unit
}
