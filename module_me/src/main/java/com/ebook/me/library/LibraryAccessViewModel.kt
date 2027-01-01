package com.ebook.me.library

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.library.LibraryExport
import com.ebook.api.library.LibraryKey
import com.ebook.api.library.LibraryKeys
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 不生成包含密码的 toString，也不进 SavedState。关闭弹窗或切换账号即丢弃。 */
class OpdsPassword(val value: String)

data class LibraryAccessState(
    val userId: Long = 0L,
    val address: ServerAddress? = null,
    val keys: List<LibraryKey> = emptyList(),
    val password: OpdsPassword? = null,
    val keyBusy: Boolean = false,
    val loadFailed: Boolean = false,
    val exporting: Boolean = false,
    val sessionId: String = UUID.randomUUID().toString(),
) : UiState {
    // ServerAddress 只含 scheme、主机和端口，baseUrl 以 / 结尾。
    val catalog get() = address?.baseUrl?.plus("opds/v2")

    /** 选择器结果只归发起它的页面会话。换号、重新登录或进程重建后即失效。 */
    internal fun acceptsExport(pickerSession: String): Boolean =
        userId > 0 && address != null && !exporting && pickerSession == sessionId

    internal fun issued(key: LibraryKey) = copy(
        keys = listOf(key.copy(secret = null)) + keys.filterNot { it.id == key.id },
        password = key.secret?.takeIf { it.isNotBlank() }?.let(::OpdsPassword),
    )
}

internal fun opdsKeyName(input: String): String? =
    input.trim().takeIf { it.codePointCount(0, it.length) in 1..100 }

sealed interface LibraryAccessIntent : UiIntent {
    data object Refresh : LibraryAccessIntent
    data class Issue(val name: String) : LibraryAccessIntent
    data class Revoke(val id: Long) : LibraryAccessIntent
    data object DismissPassword : LibraryAccessIntent
    data class Export(val sessionId: String, val destination: Uri) : LibraryAccessIntent
}

enum class AccessOperation { LOAD, ISSUE, REVOKE, EXPORT }

sealed interface LibraryAccessEffect : UiEffect {
    data object Revoked : LibraryAccessEffect
    data object MissingPassword : LibraryAccessEffect
    data object Exported : LibraryAccessEffect
    data class Failure(val operation: AccessOperation, val cause: Throwable) : LibraryAccessEffect
}

@HiltViewModel
class LibraryAccessViewModel @Inject constructor(
    private val credentials: LibraryKeys,
    private val backup: LibraryExport,
    private val sessions: SessionReader,
    private val application: Application,
    addresses: ServerAddressStore,
) : MviViewModel<LibraryAccessState, LibraryAccessIntent, LibraryAccessEffect>(
    LibraryAccessState(sessions.currentUser.value?.userId ?: 0L, addresses.effective()),
) {
    // 备份不依赖 OPDS。即使清单接口失败或在加载，用户仍可导出。
    private var activeUser: SignedInUser? = null
    private var keyTask: Job? = null
    private var backupTask: Job? = null

    override fun onFirstLoad() {
        viewModelScope.launch {
            sessions.currentUser.collect { user ->
                activeUser = user
                val owner = user?.userId ?: 0L
                keyTask?.cancel()
                backupTask?.cancel()
                setState { LibraryAccessState(owner, address) }
                if (owner > 0 && currentState.address != null) handleIntent(LibraryAccessIntent.Refresh)
            }
        }
    }

    override fun handleIntent(intent: LibraryAccessIntent) {
        val owner = activeUser ?: return
        if (owner.userId <= 0 || owner !== sessions.currentUser.value) return
        when (intent) {
            LibraryAccessIntent.DismissPassword -> setState { copy(password = null) }
            LibraryAccessIntent.Refresh -> {
                if (currentState.keyBusy) return
                keyTask = runAction(AccessOperation.LOAD) {
                    val list = credentials.keys().map { it.copy(secret = null) }
                    checkOwner(owner)
                    setState { copy(keys = list, loadFailed = false) }
                }
            }
            is LibraryAccessIntent.Issue -> {
                val name = opdsKeyName(intent.name) ?: return
                if (currentState.keyBusy || currentState.password != null) return
                keyTask = runAction(AccessOperation.ISSUE) {
                    val key = credentials.issueKey(name)
                    checkOwner(owner)
                    setState { issued(key) }
                    if (currentState.password == null) sendEffect(LibraryAccessEffect.MissingPassword)
                }
            }
            is LibraryAccessIntent.Revoke -> {
                if (currentState.keyBusy || currentState.keys.none { it.id == intent.id }) return
                keyTask = runAction(AccessOperation.REVOKE) {
                    credentials.revokeKey(intent.id)
                    checkOwner(owner)
                    setState { copy(keys = keys.filterNot { it.id == intent.id }) }
                    sendEffect(LibraryAccessEffect.Revoked)
                }
            }
            is LibraryAccessIntent.Export -> {
                if (!currentState.acceptsExport(intent.sessionId)) return
                backupTask = runAction(AccessOperation.EXPORT) {
                    withContext(Dispatchers.IO) {
                        require(intent.destination.scheme == "content")
                        checkOwner(owner)
                        writeLibraryArchive(application.cacheDir, backup::archive) {
                            if (sessions.currentUser.value !== owner || currentState.sessionId != intent.sessionId) {
                                throw CancellationException()
                            }
                            application.contentResolver.openOutputStream(intent.destination, "wt")
                        }
                    }
                    checkOwner(owner)
                    sendEffect(LibraryAccessEffect.Exported)
                }
            }
        }
    }

    private suspend fun checkOwner(owner: SignedInUser) {
        currentCoroutineContext().ensureActive()
        if (sessions.currentUser.value !== owner) throw CancellationException()
    }

    private fun runAction(operation: AccessOperation, action: suspend () -> Unit): Job {
        val owner = checkNotNull(activeUser)
        val session = currentState.sessionId
        val backup = operation == AccessOperation.EXPORT
        setState { if (backup) copy(exporting = true) else copy(keyBusy = true) }
        return viewModelScope.launch(owner.session) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkOwner(owner)
                if (operation == AccessOperation.LOAD) setState { copy(loadFailed = true) }
                sendEffect(LibraryAccessEffect.Failure(operation, e))
            } finally {
                if (currentState.sessionId == session) {
                    setState { if (backup) copy(exporting = false) else copy(keyBusy = false) }
                }
            }
        }
    }
}
