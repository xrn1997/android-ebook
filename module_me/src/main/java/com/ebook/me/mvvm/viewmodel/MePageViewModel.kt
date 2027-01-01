package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.ThemeMode
import com.ebook.common.domain.ThemeModeManager
import com.ebook.common.repository.ShelfRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.NoEffect
import com.xrn1997.common.mvi.NoIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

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
    userSessionManager: SessionReader,
    bookShelfRepository: ShelfRepository,
    themeModeManager: ThemeModeManager,
) : MviViewModel<MePageState, NoIntent, NoEffect>(
    MePageState(themeMode = themeModeManager.themeMode.value)
) {

    init {
        viewModelScope.launch {
            userSessionManager.currentUser.collectLatest { user ->
                if (user == null) {
                    setState { copy(meState = MeUiState()) }
                    return@collectLatest
                }
                user.profile.collect { profile ->
                    val me = MeUiState(
                        isLoggedIn = true,
                        nickname = profile.nickname,
                        username = user.username,
                        avatarUrl = profile.avatar,
                        userId = user.userId,
                    )
                    setState { copy(meState = me) }
                }
            }
        }
        viewModelScope.launch {
            bookShelfRepository.observeShelfStats().collect { stats ->
                setState { copy(readingStats = ReadingStats(stats.shelfCount, stats.recentBookName)) }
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
