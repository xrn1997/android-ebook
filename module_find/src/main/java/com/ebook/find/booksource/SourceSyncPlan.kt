package com.ebook.find.booksource

import com.ebook.api.entity.SourceDefinition
import com.ebook.api.entity.SourceFormat
import com.ebook.api.library.LIBRARY_MAX_RULE_BYTES
import com.ebook.api.library.LibrarySource
import com.ebook.api.library.LibrarySync
import com.ebook.api.library.ruleDigest
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.analyze.source.SourceCodec
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 预览持有用户看到的那一版。确认时不会用最新版本号重试覆盖，也不会重取别的规则上传。 */
sealed interface SourceChange {
    sealed interface Pending : SourceChange

    data class Upload(
        val definition: SourceDefinition,
        val json: String,
        val revision: Long,
        val sourceId: Long,
    ) : Pending

    data class Download(
        val previous: SourceDefinition?,
        val preview: ImportPreviewItem,
    ) : Pending

    /** 恢复只提交到服务器，旧版原文不会经过本机规则模型重编码。 */
    data class Revision(
        val head: LibrarySource,
        val historical: LibrarySource,
        val preview: ImportPreviewItem,
    ) : Pending {
        val unchanged = head.sha256 == historical.sha256 &&
            head.dialect == historical.dialect && head.name == historical.name
    }

    data class Delete(val head: LibrarySource) : Pending

    /** 只记用户确认的 URL，不一次性把所有书源的原文载入内存。 */
    data class Missing(val tags: List<String>) : Pending

    data object Same : SourceChange
    data object Invalid : SourceChange
    data object Changed : SourceChange
    data object TooLarge : SourceChange
}

data class SourceBatchResult(
    val uploaded: Int,
    val skipped: Int,
    val failed: Int,
    val firstFailure: Throwable?,
)

private val SourceDefinition.dialect: String
    get() = when (this) {
        is SourceDefinition.Native -> "android"
        is SourceDefinition.Script -> "legado"
    }

class SourceSyncPlan @Inject constructor(
    private val catalog: SourceCatalog,
    private val codec: SourceCodec,
    private val imports: SourceImportPlan,
    private val api: LibrarySync,
) {
    suspend fun prepareUpload(tag: String, remote: LibrarySource?): SourceChange {
        val definition = catalog.getDefinition(tag) ?: return SourceChange.Invalid
        val raw = when (definition) {
            is SourceDefinition.Native -> codec.exportToJson(definition.rule)
            is SourceDefinition.Script -> definition.rawJson
        }
        if (raw.toByteArray().size > LIBRARY_MAX_RULE_BYTES) return SourceChange.TooLarge
        if (definition.sourceUrl != tag || remote != null && remote.tag != tag) return SourceChange.Invalid
        if (remote != null && remote.sha256 == raw.ruleDigest() &&
            remote.dialect == definition.dialect && remote.name == definition.displayName
        ) {
            return SourceChange.Same
        }
        return SourceChange.Upload(definition, raw, remote?.revision ?: 0L, remote?.id ?: 0L)
    }

    suspend fun prepareDownload(selected: LibrarySource): SourceChange {
        val source = api.source(selected.id)
        if (source.copy(ruleJson = null) != selected.copy(ruleJson = null)) return SourceChange.Changed
        val item = checkedPreview(source) ?: return SourceChange.Invalid
        val previous = catalog.getDefinition(source.tag)
        val unchanged = when (previous) {
            is SourceDefinition.Script -> previous.rawJson == source.ruleJson
            is SourceDefinition.Native -> previous.rule == item.nativeRule
            null -> false
        }
        if (item.isValid && unchanged) return SourceChange.Same
        return SourceChange.Download(previous, item)
    }

    /** 传输层已核对原文摘要。这里用既有导入器确认顶层字段、格式与规则声明一致。 */
    private suspend fun checkedPreview(source: LibrarySource): ImportPreviewItem? {
        val item = imports.previewBackup(source.ruleJson ?: return null) ?: return null
        val dialect = when (item.format) {
            SourceFormat.NATIVE -> "android"
            SourceFormat.SCRIPT -> "legado"
        }
        return item.takeIf {
            it.displayUrl == source.tag && it.displayName == source.name && dialect == source.dialect
        }
    }

    suspend fun prepareRevision(head: LibrarySource, revision: Long): SourceChange {
        if (revision !in 1L until head.revision) return SourceChange.Invalid
        val historical = api.sourceRevision(head.id, revision)
        if (historical.id != head.id || historical.tag != head.tag || historical.revision != revision) {
            return SourceChange.Invalid
        }
        val item = checkedPreview(historical) ?: return SourceChange.Invalid
        return SourceChange.Revision(head, historical, item)
    }

    /** 预览之后即使同地址书源被删后重建，也不能拿新条目的版本号覆盖它。 */
    suspend fun publishRevision(change: SourceChange.Revision, stillOwner: () -> Boolean): Boolean {
        val head = change.head
        val old = change.historical
        if (!change.preview.isValid || change.unchanged || old.tag != head.tag || old.id != head.id) return false
        val raw = old.ruleJson ?: return false
        if (!stillOwner()) throw CancellationException()
        if (api.source(head.id).copy(ruleJson = null) != head.copy(ruleJson = null)) return false
        currentCoroutineContext().ensureActive()
        if (!stillOwner()) throw CancellationException()
        api.saveSource(old.name, head.tag, old.dialect, raw, head.revision, head.id)
        return true
    }

    suspend fun delete(change: SourceChange.Delete, stillOwner: () -> Boolean) {
        currentCoroutineContext().ensureActive()
        if (!stillOwner()) throw CancellationException()
        api.deleteSource(change.head.id, change.head.revision)
    }

    /** false 表示本机已发生变化，请求重新预览。服务端并发冲突由接口的修订号校验处理。 */
    suspend fun upload(change: SourceChange.Upload, stillOwner: () -> Boolean = { true }): Boolean {
        val definition = change.definition
        if (catalog.getDefinition(definition.sourceUrl) != definition) return false
        currentCoroutineContext().ensureActive()
        if (!stillOwner()) throw CancellationException()
        api.saveSource(
            definition.displayName, definition.sourceUrl, definition.dialect,
            change.json, change.revision, change.sourceId,
        )
        return true
    }

    /** 确认后重新排除服务器已有地址。写入只带版本 0，清单读取后才出现的同址规则也不会被覆盖。 */
    suspend fun uploadMissing(
        change: SourceChange.Missing,
        stillOwner: () -> Boolean,
        progress: (Int) -> Unit,
    ): SourceBatchResult {
        if (!stillOwner()) throw CancellationException()
        val existing = api.sources().mapTo(mutableSetOf()) { it.tag }
        var uploaded = 0
        var skipped = 0
        var failed = 0
        var firstFailure: Throwable? = null
        for ((index, tag) in change.tags.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (!stillOwner()) throw CancellationException()
            try {
                if (!existing.add(tag)) {
                    skipped++
                } else {
                    val item = prepareUpload(tag, remote = null)
                    if (item is SourceChange.Upload && upload(item, stillOwner)) uploaded++ else failed++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CoroutineAdapter.SessionExpiredException) {
                throw e
            } catch (e: Exception) {
                if (e is CoroutineAdapter.ApiException && e.code == "A0409") {
                    skipped++
                } else {
                    failed++
                    if (firstFailure == null) firstFailure = e
                }
            }
            progress(index + 1)
        }
        return SourceBatchResult(uploaded, skipped, failed, firstFailure)
    }

    suspend fun restore(change: SourceChange.Download, stillOwner: () -> Boolean = { true }): Boolean {
        val item = change.preview
        if (!item.isValid || catalog.getDefinition(item.displayUrl) != change.previous ||
            catalog.getFormatByUrl(item.displayUrl) != item.overwriteFormat
        ) return false
        currentCoroutineContext().ensureActive()
        if (!stillOwner()) throw CancellationException()
        val outcome = imports.commit(listOf(item))
        outcome.failures.firstOrNull()?.let { throw it }
        return outcome.success == 1
    }
}
