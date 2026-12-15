package com.ebook.me.mvvm.viewmodel

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ebook.common.repository.ProfileRepository
import com.ebook.common.util.reportFailure
import com.ebook.me.R
import com.ebook.me.repository.ModifyRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 编辑资料页的资料展示状态（昵称/头像单一数据源）。
 *
 * 编辑资料页与修改昵称页共用 [ModifyViewModel]，页面不再直接收集
 * [ProfileRepository] 的散流，回退与合并规则收敛在 ViewModel。
 */
data class ProfileDisplayState(
    /** 当前昵称（ProfileRepository 为主，登录链路写入） */
    val nickname: String = "",
    /** 当前头像 URL，为空时 UI 回退默认头像 */
    val avatarUrl: String = "",
)

/** 编辑资料页 / 修改昵称页 MVI 状态。 */
data class ModifyState(
    val profile: ProfileDisplayState = ProfileDisplayState(),
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 编辑资料页 / 修改昵称页用户意图。 */
sealed interface ModifyIntent : UiIntent {
    data class UpdateNickname(val name: String) : ModifyIntent
    data class UpdateProfilePhoto(val uri: Uri) : ModifyIntent
}

/** 编辑资料页 / 修改昵称页一次性副作用。 */
sealed interface ModifyEffect : UiEffect {
    data class ShowToast(val text: UiText) : ModifyEffect
    data object Finish : ModifyEffect
}

/**
 * 编辑资料 ViewModel：昵称/头像修改（编辑资料页与修改昵称页共用）。
 *
 * 资料展示经 [ModifyState.profile] 驱动（[ProfileRepository] 为主源），
 * 修改成功后更新资料流，页面自动刷新；成败提示经 [ModifyEffect.ShowToast] 下发，
 * 失败一律走共享的 [reportFailure]——会话过期已在网络层全局处置，那条路径只记日志不重复提示。
 */
@HiltViewModel
class ModifyViewModel @Inject constructor(
    private val modifyRepository: ModifyRepository,
    private val profileRepository: ProfileRepository,
) : MviViewModel<ModifyState, ModifyIntent, ModifyEffect>(ModifyState()) {

    init {
        viewModelScope.launch {
            combine(
                profileRepository.nickname,
                profileRepository.pictureUrl,
            ) { nickname, pictureUrl ->
                ProfileDisplayState(nickname = nickname, avatarUrl = pictureUrl)
            }.collect { profile ->
                setState { copy(profile = profile) }
            }
        }
    }

    override fun handleIntent(intent: ModifyIntent) {
        when (intent) {
            is ModifyIntent.UpdateNickname -> modifyNickname(intent.name)
            is ModifyIntent.UpdateProfilePhoto -> modifyProfilePhoto(intent.uri)
        }
    }

    /**
     * 提交在途闸门：昵称与头像两条修改共用一道。
     *
     * 两笔都落在同一份用户资料上，且本页的交互是独占式的（输入或选图不会并行），
     * 故一道足够：在途期间重复触发一律挡掉，避免重复 PUT 与重复提示。
     */
    private var submitInProgress = false

    /**
     * 修改昵称
     *
     * 与 [modifyProfilePhoto] 同构：闸门 → [Overlay.Loading] → 结果分流 → finally 复位。
     */
    private fun modifyNickname(name: String) {
        if (submitInProgress) return
        submitInProgress = true
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = modifyRepository.modifyNickname(name)
                result.onSuccess {
                    profileRepository.updateNickname(name)
                    sendEffect(ModifyEffect.ShowToast(UiText.Res(R.string.modify_nickname_success)))
                    sendEffect(ModifyEffect.Finish)
                }.onFailure { throwable ->
                    reportFailure(TAG, throwable) { msg ->
                        sendEffect(ModifyEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
                submitInProgress = false
            }
        }
    }

    /**
     * 修改头像
     *
     * @param uri 图片路径
     */
    private fun modifyProfilePhoto(uri: Uri) {
        if (submitInProgress) return
        submitInProgress = true
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = modifyRepository.modifyProfilePhoto(uri)
                result.onSuccess { url ->
                    sendEffect(ModifyEffect.ShowToast(UiText.Res(R.string.modify_avatar_success)))
                    if (url.isNotEmpty()) {
                        profileRepository.updatePicture(url)
                    }
                }.onFailure { exception ->
                    // 固定前缀（上传头像失败：）走资源，动态错误文案经 %1$s 注入
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(ModifyEffect.ShowToast(UiText.Res(R.string.modify_avatar_failed, msg)))
                    }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
                submitInProgress = false
            }
        }
    }
}
