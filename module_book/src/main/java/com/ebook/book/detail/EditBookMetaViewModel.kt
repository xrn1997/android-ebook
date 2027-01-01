package com.ebook.book.detail

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.SessionReader
import com.ebook.common.repository.BookMatch
import com.ebook.common.repository.CommentKeys
import com.ebook.common.repository.CommentRepository
import com.ebook.common.repository.ShelfRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface EditBookNotice {
    data class LoadFailed(val cause: Throwable) : EditBookNotice
    data class CommentsMigrated(val count: Int) : EditBookNotice
    data object MigrateFailed : EditBookNotice
    data object Saved : EditBookNotice
    data class SaveFailed(val cause: Throwable) : EditBookNotice
    data class RemoveFailed(val cause: Throwable) : EditBookNotice
}

data class EditBookMetaState(
    val matchName: String = "",
    val matchAuthor: String = "",
    val primaryKey: String = "",
    val associatedKeys: List<String> = emptyList(),
    val busy: Boolean = false,
) : UiState

sealed interface EditBookMetaIntent : UiIntent {
    data class Init(val entryId: String) : EditBookMetaIntent
    data class Save(val newMatchName: String, val newMatchAuthor: String) : EditBookMetaIntent
    data class RemoveAssociatedKey(val keyToRemove: String) : EditBookMetaIntent
}

/** 修键面板一次性副作用。 */
sealed interface EditBookMetaEffect : UiEffect {
    data class ShowNotice(val notice: EditBookNotice, val finishAfter: Boolean) : EditBookMetaEffect
}

@HiltViewModel
class EditBookMetaViewModel @Inject constructor(
    private val shelves: ShelfRepository,
    private val commentKeys: CommentKeys,
    private val commentRepository: CommentRepository,
    private val sessions: SessionReader,
) : MviViewModel<EditBookMetaState, EditBookMetaIntent, EditBookMetaEffect>(EditBookMetaState(busy = true)) {
    private val owner = sessions.currentUser.value
    private var match: BookMatch? = null
    private var initialized = false

    override fun handleIntent(intent: EditBookMetaIntent) {
        if (intent is EditBookMetaIntent.Init) {
            if (initialized) return
            initialized = true
        } else if (currentState.busy || match == null) return

        setState { copy(busy = true) }
        viewModelScope.launch {
            try {
                when (intent) {
                    is EditBookMetaIntent.Init -> {
                        val url = checkNotNull(shelves.findEntryUrl(intent.entryId)) { "书架条目已移除" }
                        val snapshot = commentKeys.getBookMatch(url)
                        check(snapshot.entryId == intent.entryId) { "书架条目已更换" }
                        display(snapshot)
                    }
                    is EditBookMetaIntent.RemoveAssociatedKey ->
                        display(commentKeys.splitBook(checkNotNull(match), intent.keyToRemove))
                    is EditBookMetaIntent.Save -> save(checkNotNull(match), intent)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val notice = when (intent) {
                    is EditBookMetaIntent.Init -> EditBookNotice.LoadFailed(e)
                    is EditBookMetaIntent.RemoveAssociatedKey -> EditBookNotice.RemoveFailed(e)
                    is EditBookMetaIntent.Save -> EditBookNotice.SaveFailed(e)
                }
                setState { copy(busy = false) }
                sendEffect(EditBookMetaEffect.ShowNotice(notice, finishAfter = match == null))
            }
        }
    }

    private fun display(snapshot: BookMatch) {
        match = snapshot
        setState {
            EditBookMetaState(snapshot.name, snapshot.author, snapshot.primaryKey, snapshot.associatedKeys.toList())
        }
    }

    private suspend fun save(expected: BookMatch, intent: EditBookMetaIntent.Save) {
        val key = commentKeys.updateMatchMeta(expected, intent.newMatchName, intent.newMatchAuthor)
        val notice = when {
            key == expected.primaryKey || owner == null -> EditBookNotice.Saved
            sessions.currentUser.value !== owner -> EditBookNotice.MigrateFailed
            else -> withContext(owner.session) {
                commentRepository.migrateMyComments(expected.primaryKey, key).fold(
                    onSuccess = { EditBookNotice.CommentsMigrated(it) },
                    onFailure = { EditBookNotice.MigrateFailed },
                )
            }
        }
        sendEffect(EditBookMetaEffect.ShowNotice(notice, finishAfter = true))
    }
}
