package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.store.BookStore
import com.ebook.common.util.formatSize
import com.ebook.me.repository.CacheEntry
import com.ebook.me.repository.CacheModel
import com.ebook.me.repository.CacheType
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 缓存管理页 MVI 状态。 */
data class CacheManageState(
    val cacheState: CacheManageViewModel.CacheUiState = CacheManageViewModel.CacheUiState(),
    val detailState: CacheManageViewModel.CacheDetailState? = null,
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 缓存管理页用户意图。 */
sealed interface CacheManageIntent : UiIntent {
    data object Refresh : CacheManageIntent
    data class OpenDetail(val type: CacheType) : CacheManageIntent
    data object DismissDetail : CacheManageIntent
    data class ClearCategory(val type: CacheType) : CacheManageIntent
    data object ClearAll : CacheManageIntent
}

/** 缓存管理页一次性副作用。 */
sealed interface CacheManageEffect : UiEffect {
    data class Cleared(val type: CacheType?) : CacheManageEffect
    data object Incomplete : CacheManageEffect
}

@HiltViewModel
class CacheManageViewModel @Inject constructor(
    private val cacheModel: CacheModel,
    private val bookStore: BookStore,
) : MviViewModel<CacheManageState, CacheManageIntent, CacheManageEffect>(CacheManageState()) {

    /** 分类条目 UI 状态：类型 + 可读大小（展示文案在 Screen 层按类型映射） */
    data class CacheItemState(val type: CacheType, val sizeText: String)

    /**
     * 页面整体状态：分类明细 + 总占用。
     *
     * totalText 为空串表示「计算中」，占位文案（--）由 UI 层经资源解析；
     * totalBytes 驱动「清理全部」按钮可用态。
     */
    data class CacheUiState(
        val items: List<CacheItemState> = emptyList(),
        val totalText: String = "",
        val totalBytes: Long = 0L,
        /** 书籍内容占用（不参与清理、不计入 [totalBytes]：删书只在书架长按；这一行可点回书架） */
        val booksSizeText: String = "",
        /** 藏书数（与 [booksSizeText] 同一行呈现；不含导入中断的 `.tmp` 半成品） */
        val bookCount: Int = 0,
    )

    /**
     * 分类明细 BottomSheet 状态：null 表示关闭。
     *
     * 打开时先置 loading 态（IO 列目录耗时），列表到达后展示文件/目录明细，
     * 用户在看清内容后通过底部按钮显式触发清理。
     */
    data class CacheDetailState(
        val type: CacheType,
        val entries: List<CacheEntry> = emptyList(),
        val sizeText: String = "",
        val loading: Boolean = true,
    )

    init {
        refresh()
    }

    override fun handleIntent(intent: CacheManageIntent) {
        when (intent) {
            CacheManageIntent.Refresh -> refresh()
            is CacheManageIntent.OpenDetail -> openDetail(intent.type)
            CacheManageIntent.DismissDetail -> dismissDetail()
            is CacheManageIntent.ClearCategory -> clear(intent.type)
            CacheManageIntent.ClearAll -> clear(null)
        }
    }

    /** 重算分类明细（进入页面 / 外部触发刷新时调用） */
    private var reading: Job? = null
    private var detailJob: Job? = null

    private fun refresh() {
        if (currentState.overlay == Overlay.Loading) return
        reading?.cancel()
        reading = viewModelScope.launch { refreshInternal() }
    }

    /** 打开某分类的明细 BottomSheet（条目在 IO 线程加载） */
    private fun openDetail(type: CacheType) {
        detailJob?.cancel()
        setState { copy(detailState = CacheDetailState(type = type, sizeText = currentSizeText(type))) }
        detailJob = viewModelScope.launch {
            val entries = cacheModel.cacheEntries(type)
            // 用户可能已关闭或清理 Sheet，仅仍在查看该次打开时更新，避免旧快照覆盖新结果
            setState {
                if (detailState?.type == type) {
                    copy(
                        detailState = CacheDetailState(
                            type = type,
                            entries = entries,
                            sizeText = formatSize(entries.sumOf { it.sizeBytes }),
                            loading = false,
                        )
                    )
                } else {
                    this
                }
            }
        }
    }

    /** 关闭明细 BottomSheet */
    private fun dismissDetail() {
        detailJob?.cancel()
        detailJob = null
        setState { copy(detailState = null) }
    }

    /** 当前分类在列表页的大小文案（Sheet 打开瞬间先用它，列表加载后替换为精确合计） */
    private fun currentSizeText(type: CacheType): String =
        currentState.cacheState.items.firstOrNull { it.type == type }?.sizeText ?: ""

    private fun clear(type: CacheType?) {
        if (currentState.overlay == Overlay.Loading) return
        reading?.cancel()
        detailJob?.cancel()
        detailJob = null
        setState { copy(overlay = Overlay.Loading, detailState = null) }
        viewModelScope.launch {
            try {
                val complete = cacheModel.clear(type)
                refreshInternal()
                sendEffect(if (complete) CacheManageEffect.Cleared(type) else CacheManageEffect.Incomplete)
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }

    private suspend fun refreshInternal() {
        val breakdown = cacheModel.cacheBreakdown()
        // 书籍的占用与册数由内容仓库一次遍历给出（它才知道目录形状）
        val usage = withContext(Dispatchers.IO) { bookStore.storageUsage() }
        val nextCache = CacheUiState(
            items = listOf(
                CacheItemState(CacheType.IMAGE, formatSize(breakdown.imageBytes)),
                CacheItemState(CacheType.TEMP, formatSize(breakdown.tempBytes)),
                CacheItemState(CacheType.OTHER, formatSize(breakdown.otherBytes)),
            ),
            totalText = formatSize(breakdown.totalBytes),
            totalBytes = breakdown.totalBytes,
            booksSizeText = formatSize(usage.bytes),
            bookCount = usage.bookCount,
        )
        setState { copy(cacheState = nextCache) }
    }
}
