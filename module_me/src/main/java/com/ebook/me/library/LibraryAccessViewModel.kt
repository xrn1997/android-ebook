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
import com.ebook.common.domain.SignedInPage
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    val simulated: Boolean = false,
) : UiState {
    val needsServer get() = !simulated && address == null
    // ServerAddress 只含 scheme、主机和端口，baseUrl 以 / 结尾。
    val catalog get() = address?.baseUrl?.plus("opds/v2")

    /** 选择器结果只归发起它的页面会话。换号、重新登录或进程重建后即失效。 */
    internal fun acceptsExport(pickerSession: String): Boolean =
        userId > 0 && !needsServer && !exporting && pickerSession == sessionId

    internal fun issued(key: LibraryKey) = copy(
        keys = listOf(key.copy(secret = null)) + keys.filterNot { it.id == key.id },
        password = key.secret?.takeIf { it.isNotBlank() }?.let(::OpdsPassword),
    )
}

internal fun opdsKeyName(input: String): String? =
    input.trim().takeIf { it.codePointCount(0, it.length) in 1..100 }

sealed interface LibraryAccessIntent : UiIntent {
    data object Refresh : LibraryAccessIntent
    data class Issue(val sessionId: String, val name: String) : LibraryAccessIntent
    data class Revoke(val sessionId: String, val id: Long) : LibraryAccessIntent
    data class DismissPassword(val expected: OpdsPassword) : LibraryAccessIntent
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
    LibraryAccessState(
        userId = sessions.currentUser.value?.userId ?: 0L,
        address = if (credentials.isSimulated) null else addresses.effective(),
        simulated = credentials.isSimulated,
    ),
) {
    // 备份不依赖 OPDS。即使清单接口失败或在加载，用户仍可导出。
    private var page: SignedInPage? = null

    override fun onFirstLoad() {
        SignedInPage.follow(viewModelScope, sessions) { login ->
            page = login
            val owner = login?.currentOwner?.userId ?: 0L
            setState { LibraryAccessState(owner, address, simulated = simulated) }
            if (owner > 0 && !currentState.needsServer) handleIntent(LibraryAccessIntent.Refresh)
        }
    }

    override fun handleIntent(intent: LibraryAccessIntent) {
        val login = page ?: return
        if (!login.isCurrent() || currentState.needsServer) return
        when (intent) {
            is LibraryAccessIntent.DismissPassword -> if (currentState.password === intent.expected) {
                setState { copy(password = null) }
            }
            LibraryAccessIntent.Refresh -> {
                if (currentState.keyBusy) return
                login.runAction(AccessOperation.LOAD) {
                    val list = credentials.keys().map { it.copy(secret = null) }
                    login.ensureCurrent()
                    setState { copy(keys = list, loadFailed = false) }
                }
            }
            is LibraryAccessIntent.Issue -> {
                if (intent.sessionId != currentState.sessionId) return
                val name = opdsKeyName(intent.name) ?: return
                if (currentState.keyBusy || currentState.password != null) return
                login.runAction(AccessOperation.ISSUE) {
                    val key = credentials.issueKey(name)
                    login.ensureCurrent()
                    setState { issued(key) }
                    if (currentState.password == null) sendEffect(LibraryAccessEffect.MissingPassword)
                }
            }
            is LibraryAccessIntent.Revoke -> {
                if (intent.sessionId != currentState.sessionId) return
                if (currentState.keyBusy || currentState.keys.none { it.id == intent.id }) return
                login.runAction(AccessOperation.REVOKE) {
                    credentials.revokeKey(intent.id)
                    login.ensureCurrent()
                    setState { copy(keys = keys.filterNot { it.id == intent.id }) }
                    sendEffect(LibraryAccessEffect.Revoked)
                }
            }
            is LibraryAccessIntent.Export -> {
                if (!currentState.acceptsExport(intent.sessionId)) return
                login.runAction(AccessOperation.EXPORT) {
                    withContext(Dispatchers.IO) {
                        require(intent.destination.scheme == "content")
                        login.ensureCurrent()
                        writeLibraryArchive(application.cacheDir, backup::archive) {
                            if (!login.isCurrent() || currentState.sessionId != intent.sessionId) {
                                throw CancellationException()
                            }
                            application.contentResolver.openOutputStream(intent.destination, "wt")
                        }
                    }
                    login.ensureCurrent()
                    sendEffect(LibraryAccessEffect.Exported)
                }
            }
        }
    }

    private fun SignedInPage.runAction(operation: AccessOperation, action: suspend () -> Unit) {
        val backup = operation == AccessOperation.EXPORT
        setState { if (backup) copy(exporting = true) else copy(keyBusy = true) }
        launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureCurrent()
                if (operation == AccessOperation.LOAD) setState { copy(loadFailed = true) }
                sendEffect(LibraryAccessEffect.Failure(operation, e))
            } finally {
                if (isCurrent()) {
                    setState { if (backup) copy(exporting = false) else copy(keyBusy = false) }
                }
            }
        }
    }
}
