package com.ebook.book.detail

import androidx.lifecycle.viewModelScope
import com.ebook.common.repository.CommentKeys
import com.ebook.common.repository.CommentRepository
import com.ebook.common.repository.ShelfRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 修键面板的一次性**语义结论**：只带语义与数字，句子归 [EditBookMetaActivity]（ADR-0061）。
 */
sealed interface EditBookNotice {

    /** 匹配信息与关联键没读出来（Room / 仓库异常） */
    data class LoadFailed(val cause: Throwable) : EditBookNotice

    /** 键已变化、本人评论迁移成功：[count] 是迁移条数（`edit_book_meta_migrated_toast` 的占位） */
    data class CommentsMigrated(val count: Int) : EditBookNotice

    /**
     * 键已切过去、评论还留在旧桶。
     */
    data object MigrateFailed : EditBookNotice

    /** 键等价（只更新元数据、没有迁移发生）：面板会静默关闭，得有一条确认 */
    data object Saved : EditBookNotice

    /** 保存流程整体失败（键没动、数据没改，面板保持打开） */
    data class SaveFailed(val cause: Throwable) : EditBookNotice

    /** 移除关联键失败 */
    data class RemoveFailed(val cause: Throwable) : EditBookNotice
}

/** 修键面板 UI 状态 */
data class EditBookMetaState(
    /** 主匹配名（输入框初始值） */
    val matchName: String = "",
    /** 匹配作者（输入框初始值，可空） */
    val matchAuthor: String = "",
    /** 当前主键（只读展示） */
    val primaryKey: String = "",
    /** 已关联的 secondary 键列表（合并历史，可移除） */
    val associatedKeys: List<String> = emptyList(),
) : UiState

/** 修键面板用户意图。 */
sealed interface EditBookMetaIntent : UiIntent {
    data class Init(val noteUrl: String) : EditBookMetaIntent
    data class Save(val newMatchName: String, val newMatchAuthor: String) : EditBookMetaIntent
    data class RemoveAssociatedKey(val keyToRemove: String) : EditBookMetaIntent
}

/** 修键面板一次性副作用。 */
sealed interface EditBookMetaEffect : UiEffect {
    data class ShowNotice(val notice: EditBookNotice, val finishAfter: Boolean) : EditBookMetaEffect
}

/**
 * 修键面板 ViewModel（spec §9.3）。
 *
 * 展示当前书的匹配名/作者/主键/已关联键列表。用户编辑匹配名/作者后：
 * 1. 重算评论键（CommentKey.compute）
 * 2. 旧主键降级、新键成为主键
 * 3. 迁移本人旧评论到新键桶
 */
@HiltViewModel
class EditBookMetaViewModel @Inject constructor(
    private val commentKeys: CommentKeys,
    private val bookShelfRepository: ShelfRepository,
    private val commentRepository: CommentRepository,
) : MviViewModel<EditBookMetaState, EditBookMetaIntent, EditBookMetaEffect>(EditBookMetaState()) {

    private var noteUrl: String = ""
    private var initialized: Boolean = false

    override fun handleIntent(intent: EditBookMetaIntent) {
        when (intent) {
            is EditBookMetaIntent.Init -> {
                if (initialized) return
                initialized = true
                noteUrl = intent.noteUrl
                loadState()
            }
            is EditBookMetaIntent.Save -> save(intent.newMatchName, intent.newMatchAuthor)
            is EditBookMetaIntent.RemoveAssociatedKey -> removeAssociatedKey(intent.keyToRemove)
        }
    }

    /**
     * 加载当前书的匹配信息与关联键列表。
     */
    private fun loadState() {
        viewModelScope.launch {
            try {
                val rows = commentKeys.getBookGroupRows(noteUrl)
                val shelf = bookShelfRepository.getBookByUrl(noteUrl)
                val primary = rows.firstOrNull { it.isPrimary }?.commentKey
                setState {
                    EditBookMetaState(
                        matchName = shelf?.matchName ?: shelf?.bookInfo?.name ?: "",
                        matchAuthor = shelf?.matchAuthor ?: shelf?.bookInfo?.author ?: "",
                        primaryKey = primary ?: "",
                        associatedKeys = rows.filter { !it.isPrimary }.map { it.commentKey },
                    )
                }
            } catch (e: Exception) {
                Logger.e(TAG, "loadState 失败", e)
                sendEffect(EditBookMetaEffect.ShowNotice(EditBookNotice.LoadFailed(e), finishAfter = false))
            }
        }
    }

    /**
     * 保存：重算键 → 切主键 → 迁移本人评论。
     */
    private fun save(newMatchName: String, newMatchAuthor: String) {
        viewModelScope.launch {
            try {
                val (oldKey, newKey) = commentKeys.updateMatchMeta(
                    noteUrl, newMatchName, newMatchAuthor
                )
                if (oldKey != newKey) {
                    val result = commentRepository.migrateMyComments(oldKey, newKey)
                    result.onSuccess { migratedCount ->
                        sendEffect(
                            EditBookMetaEffect.ShowNotice(
                                EditBookNotice.CommentsMigrated(migratedCount),
                                finishAfter = true,
                            )
                        )
                    }
                    // 键已经切过去了、评论还留在旧桶：半成功先提示、后关页
                    result.onFailure {
                        sendEffect(
                            EditBookMetaEffect.ShowNotice(
                                EditBookNotice.MigrateFailed,
                                finishAfter = true,
                            )
                        )
                    }
                } else {
                    // 键等价：补一条确认后关闭
                    sendEffect(EditBookMetaEffect.ShowNotice(EditBookNotice.Saved, finishAfter = true))
                }
                loadState()
            } catch (e: Exception) {
                Logger.e(TAG, "save 失败", e)
                sendEffect(EditBookMetaEffect.ShowNotice(EditBookNotice.SaveFailed(e), finishAfter = false))
            }
        }
    }

    /**
     * 拆分：从并集里删掉一个 secondary 键。
     */
    private fun removeAssociatedKey(keyToRemove: String) {
        viewModelScope.launch {
            try {
                commentKeys.splitBook(noteUrl, keyToRemove)
                loadState()
            } catch (e: Exception) {
                Logger.e(TAG, "removeAssociatedKey 失败", e)
                sendEffect(EditBookMetaEffect.ShowNotice(EditBookNotice.RemoveFailed(e), finishAfter = false))
            }
        }
    }
}
