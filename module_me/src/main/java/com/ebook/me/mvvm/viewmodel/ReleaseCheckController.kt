package com.ebook.me.mvvm.viewmodel

import com.ebook.me.repository.ReleaseCheckResult
import com.ebook.me.repository.ReleaseStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 设置页共用一个检查任务。用户手动检查时，已在进行的静默请求也会显示结果。 */
internal class ReleaseCheckController(
    private val state: ReleaseStateStore,
    private val checkLatestRelease: suspend () -> ReleaseCheckResult?,
    private val scope: CoroutineScope,
) {
    private val _uiState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val uiState = _uiState.asStateFlow()

    private val _hasUpdateAvailable = MutableStateFlow(state.hasUpdateAvailable)
    val hasUpdateAvailable = _hasUpdateAvailable.asStateFlow()

    private var checkJob: Job? = null

    fun refresh() {
        _hasUpdateAvailable.value = state.hasUpdateAvailable
        if (state.shouldAutoRefresh()) launchCheck()
    }

    fun check() {
        _uiState.value = UpdateState.Checking
        launchCheck()
    }

    private fun launchCheck() {
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            val result = checkLatestRelease()
            ensureActive()
            val hasUpdate = result?.let(state::recordConclusion)
            if (hasUpdate != null) _hasUpdateAvailable.value = hasUpdate
            if (_uiState.value == UpdateState.Checking) {
                _uiState.value = when {
                    result == null || hasUpdate == null -> UpdateState.CheckError
                    hasUpdate -> UpdateState.HasUpdate(result)
                    else -> UpdateState.UpToDate
                }
            }
        }
    }

    fun consumeDialog() {
        if (_uiState.value == UpdateState.Checking) checkJob?.cancel()
        _uiState.value = UpdateState.Idle
    }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class HasUpdate(val result: ReleaseCheckResult) : UpdateState
    data object CheckError : UpdateState
}
