package com.ebook.find.booksource

import androidx.lifecycle.viewModelScope
import com.ebook.api.entity.SourceFormat
import com.ebook.common.analyze.source.BookSourceItem
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.analyze.source.SourceCodec
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 书源管理页用户意图。 */
sealed interface BookSourceIntent : UiIntent {
    data class SetDefaultSource(val url: String) : BookSourceIntent
    data class SetEnabled(val url: String, val enabled: Boolean) : BookSourceIntent
    data class RemoveSource(val url: String) : BookSourceIntent
    data class ConfirmImport(val items: List<ImportPreviewItem>) : BookSourceIntent
    data object DismissPreview : BookSourceIntent
}

/** 书源管理页一次性副作用。 */
sealed interface BookSourceEffect : UiEffect {
    data class ShowNotice(val notice: BookSourceViewModel.Notice) : BookSourceEffect
    data class ReportError(val error: Throwable) : BookSourceEffect
}

/** 清单展示两种格式。导入判定交给 [SourceImportPlan]，单条与批量导出均只支持原生规则。 */
@HiltViewModel
class BookSourceViewModel @Inject constructor(
    private val sourceCatalog: SourceCatalog,
    private val sourceAdmin: SourceAdmin,
    private val sourceCodec: SourceCodec,
    private val importPlan: SourceImportPlan,
) : MviViewModel<BookSourceViewModel.BookSourcePageState, BookSourceIntent, BookSourceEffect>(
    BookSourcePageState()
) {

    /** 页面一次性提示（只带语义与参数，文案由 UI 层经字符串资源解析） */
    sealed interface Notice {
        /** 整段文本读不出任何书源对象（不是 JSON，或数组里没有对象） */
        data object ImportUnreadable : Notice

        /** 要删的行已不在库里（多为另一处界面刚删过） */
        data object DeleteMissing : Notice

        /** 覆盖计入成功，预览后变动的条目计入失败。 */
        data class Imported(
            val success: Int,
            val overwritten: Int,
            val failed: Int,
            val conflicts: Int = 0,
        ) : Notice
    }

    /**
     * 页面状态：清单 + 默认源 + 导入预览 + 一次性提示。
     *
     * 由 [SourceCatalog.observeSources]（含禁用项，排序 `weight ASC, addedAt ASC, url ASC`）
     * 与 [SourceCatalog.observeDefaultSource]（永不为禁用态；全部禁用时为 null）合并而来，
     * UI 只订阅这一条流，不在 Composable 里散落多条 collect 与回落判断。
     *
     * 清单项用 [BookSourceItem] 而不是裸规则：[BookSourceItem.format] 决定「脚本」出身标记与
     * 导出入口的取舍，而这个事实只在 `book_source` 表的 `format` 列里、规则对象没有。
     * `book_source` 表里每一行都是用户导入的，删除无保护——[removeSource] 的分流只需判
     * 「清单里还有没有这一行」。
     */
    data class BookSourcePageState(
        val sources: List<BookSourceItem> = emptyList(),
        val defaultSourceUrl: String? = null,
        val preview: List<ImportPreviewItem>? = null,
    ) : UiState {
        /**
         * 「共 X 个书源，已启用 Y 个」里的 Y。
         *
         * 两个数**都把脚本书源算进去**：它们是清单里真实存在的行（看得到、能开关），
         * 汇总行把它们排除在外就会与用户眼前的行数对不上。
         * 2e 起书城切换器对脚本行放开，Y 与书城可切数重新一致；
         * 「启用」与「默认源资格」的口径都来自条目面，不再有「看得到切不到」的差集。
         */
        val enabledCount: Int get() = sources.count { it.rule.enabled }
    }

    init {
        viewModelScope.launch {
            combine(
                sourceCatalog.observeSources(),
                sourceCatalog.observeDefaultSource(),
            ) { sources, defaultSource ->
                sources to defaultSource?.sourceUrl
            }.collect { (sources, defaultUrl) ->
                setState {
                    copy(
                        sources = sources,
                        defaultSourceUrl = defaultUrl,
                    )
                }
            }
        }
    }

    override fun handleIntent(intent: BookSourceIntent) {
        when (intent) {
            is BookSourceIntent.SetDefaultSource -> changeSource { setDefaultSource(intent.url) }
            is BookSourceIntent.SetEnabled -> changeSource { setEnabled(intent.url, intent.enabled) }
            is BookSourceIntent.RemoveSource -> removeSource(intent.url)
            is BookSourceIntent.ConfirmImport -> confirmImport(intent.items)
            BookSourceIntent.DismissPreview -> dismissPreview()
        }
    }

    private fun dismissPreview() {
        setState { copy(preview = null) }
    }

    private fun changeSource(change: suspend SourceAdmin.() -> Result<Unit>) {
        viewModelScope.launch {
            sourceAdmin.change().onFailure { sendEffect(BookSourceEffect.ReportError(it)) }
        }
    }

    /** 区分条目已消失和写入失败，不能从异常文案反推。 */
    private fun removeSource(url: String) {
        viewModelScope.launch {
            sourceAdmin.removeSource(url).onFailure { e ->
                val rowStillListed = currentState.sources.any { it.rule.url == url }
                if (rowStillListed) {
                    sendEffect(BookSourceEffect.ReportError(e))
                } else {
                    sendEffect(BookSourceEffect.ShowNotice(Notice.DeleteMissing))
                }
            }
        }
    }

    /**
     * 解析导入文本，产出预览清单并置入状态流；**只读不落库**。
     *
     * 解析（切顶层对象、判出身、解码、校验、覆盖判定）全部收在 [SourceImportPlan]；
     * 本类只把结果放进状态流，并在整段读不出内容时发 [Notice.ImportUnreadable]。
     *
     * @return 预览项列表；空表表示整段文本读不出任何书源对象
     */
    suspend fun parseImportJson(jsonStr: String): List<ImportPreviewItem> =
        when (val result = withContext(Dispatchers.Default) { importPlan.parse(jsonStr) }) {
            is SourceImportPlan.ParseResult.Parsed -> {
                setState { copy(preview = result.items) }
                result.items
            }

            SourceImportPlan.ParseResult.Unreadable -> {
                setState { copy(preview = null) }
                sendEffect(BookSourceEffect.ShowNotice(Notice.ImportUnreadable))
                emptyList()
            }
        }

    /** 先消费本次预览，防止重复确认或旧任务收尾时关闭下一份预览。 */
    private fun confirmImport(items: List<ImportPreviewItem>) {
        if (currentState.preview !== items) return
        dismissPreview()
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { importPlan.commit(items) }
            result.failures.forEach { sendEffect(BookSourceEffect.ReportError(it)) }
            sendEffect(
                BookSourceEffect.ShowNotice(
                    Notice.Imported(
                        success = result.success,
                        overwritten = result.overwritten,
                        failed = result.failed,
                        conflicts = result.conflicts,
                    )
                )
            )
        }
    }

    // 创建文档时页面可能重建。仅在当前 VM 保留待写快照，避免把整包 JSON 塞进 Bundle。
    private var pendingExport: String? = null

    internal fun stageExport(json: String): Boolean {
        if (pendingExport != null) return false
        pendingExport = json
        return true
    }

    internal fun takeExport(): String? = pendingExport.also { pendingExport = null }

    /** 导出包含禁用项。没有原生规则时返回空串，页面不打开文件选择器。 */
    suspend fun exportAll(): String {
        val rules = sourceCatalog.getAllSources()
        if (rules.isEmpty()) return ""
        return rules.joinToString(prefix = "[\n", postfix = "\n]", separator = ",\n") {
            sourceCodec.exportToJson(it)
        }
    }

    /** 脚本条目的 rule 只是展示用的占位对象，不能作为原生规则导出。 */
    fun exportSourceJson(item: BookSourceItem): String? =
        if (item.format == SourceFormat.NATIVE) sourceCodec.exportToJson(item.rule) else null
}
