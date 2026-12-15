package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.CommentTime
import com.ebook.common.repository.CommentRepository
import com.ebook.common.util.reportFailure
import com.ebook.me.R
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 我的评论页 MVI 状态。 */
data class MyCommentState(
    val comments: List<BookComment> = emptyList(),
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 我的评论页用户意图。 */
sealed interface MyCommentIntent : UiIntent {
    data object Refresh : MyCommentIntent
    data class DeleteComment(val id: Long) : MyCommentIntent
}

/** 我的评论页一次性副作用。 */
sealed interface MyCommentEffect : UiEffect {
    data class ShowToast(val text: UiText) : MyCommentEffect
}

/**
 * 我的评论页 ViewModel：当前用户全部章节评论的拉取与删除。
 *
 * 评论无分页（一次性全量拉取），客户端按 addTime 倒序展示；
 * 删除成功后重新拉取全量（服务端为唯一数据源，不做本地移除拼接）。
 */
@HiltViewModel
class CommentViewModel @Inject constructor(
    private val commentRepository: CommentRepository,
) : MviViewModel<MyCommentState, MyCommentIntent, MyCommentEffect>(MyCommentState()) {

    override fun onFirstLoad() {
        refreshData()
    }

    override fun handleIntent(intent: MyCommentIntent) {
        when (intent) {
            MyCommentIntent.Refresh -> refreshData()
            is MyCommentIntent.DeleteComment -> deleteComment(intent.id)
        }
    }

    /**
     * 首屏加载/空态经 [OverlayState] 互斥表达：
     * Loading（加载中遮罩）→ None（有数据）或 NoData（空数据）。
     * 失败：列表为空时进入 NoData + Toast 提示（语义见 MyCommentActivity KDoc）。
     */
    private fun refreshData() {
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            val result = commentRepository.getUserComments()
            result.onSuccess { data ->
                // 时间口径（解析格式、到秒精度）收口在 CommentTime，两个页面共用同一把排序键
                val sortedComments = data.sortedByDescending { CommentTime.sortMillis(it.addTime) }
                setState {
                    copy(
                        comments = sortedComments,
                        overlay = if (sortedComments.isEmpty()) Overlay.NoData else Overlay.None,
                    )
                }
            }.onFailure { exception ->
                // 会话过期只记日志（全局已提示过一次），其余弹文案；
                // 覆盖层形态两类不同：过期时不摆「暂无数据」，交给全局跳转处置
                val silenced = reportFailure(TAG, exception) { msg ->
                    sendEffect(MyCommentEffect.ShowToast(UiText.Raw(msg)))
                }
                // 首屏失败（列表仍空）显示空态 + Toast；已有数据刷新失败保持列表
                setState {
                    copy(overlay = if (!silenced && comments.isEmpty()) Overlay.NoData else Overlay.None)
                }
            }
        }
    }

    /** 删除单条评论：成功后刷新列表，失败经副作用提示（会话过期已全局处置）。 */
    private fun deleteComment(id: Long) {
        viewModelScope.launch {
            val result = commentRepository.deleteComment(id)
            result.onSuccess {
                sendEffect(MyCommentEffect.ShowToast(UiText.Res(R.string.my_comment_delete_success)))
                refreshData()
            }.onFailure { exception ->
                reportFailure(TAG, exception) { msg ->
                    sendEffect(MyCommentEffect.ShowToast(UiText.Raw(msg)))
                }
            }
        }
    }
}
