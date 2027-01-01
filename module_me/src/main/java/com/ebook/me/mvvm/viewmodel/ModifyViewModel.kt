package com.ebook.me.mvvm.viewmodel

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.SessionReader
import com.ebook.me.repository.ModifyRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ProfileDisplayState(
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
    data class Submitted(val result: Result<Unit>) : ModifyEffect
    data object Finish : ModifyEffect
}

@HiltViewModel
class ModifyViewModel @Inject constructor(
    private val modifyRepository: ModifyRepository,
    private val sessions: SessionReader,
) : MviViewModel<ModifyState, ModifyIntent, ModifyEffect>(ModifyState()) {
    private val owner = sessions.currentUser.value
    private var submission: Job? = null

    init {
        viewModelScope.launch {
            sessions.currentUser.collectLatest { user ->
                if (user == null || user !== owner) {
                    submission?.cancel()
                    setState { ModifyState() }
                    sendEffect(ModifyEffect.Finish)
                    return@collectLatest
                }
                user.profile.collect {
                    val display = ProfileDisplayState(it.nickname, it.avatar)
                    setState { copy(profile = display) }
                }
            }
        }
    }

    override fun handleIntent(intent: ModifyIntent) {
        val user = owner ?: return
        if (user !== sessions.currentUser.value || submission?.isActive == true) return
        submission = viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = when (intent) {
                    is ModifyIntent.UpdateNickname -> modifyRepository.modifyNickname(user, intent.name)
                    is ModifyIntent.UpdateProfilePhoto -> modifyRepository.modifyProfilePhoto(user, intent.uri)
                }
                if (user !== sessions.currentUser.value) return@launch
                sendEffect(ModifyEffect.Submitted(result))
                if (result.isSuccess && intent is ModifyIntent.UpdateNickname) sendEffect(ModifyEffect.Finish)
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }
}
