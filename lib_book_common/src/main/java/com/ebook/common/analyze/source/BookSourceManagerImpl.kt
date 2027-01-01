package com.ebook.common.analyze.source

import android.content.Context
import androidx.core.content.edit
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.ScriptSourceRule
import com.ebook.api.entity.SourceDefinition
import com.ebook.api.entity.SourceFormat
import com.ebook.db.dao.BookSourceDao
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookSourceEntity
import com.ebook.source.analyze.AggregateSearchEvent
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.JsoupBookParser
import com.ebook.source.analyze.ScriptBookParser
import com.ebook.source.sandbox.JsSandboxHost
import com.ebook.source.script.ScriptExplore
import com.xrn1997.common.util.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * 书源清单以 Room 为准，默认源由 [defaultFromRows] 现算，SP 只记录用户上次选择。
 * 解析器共用 [SourceParserCache]，默认源也按 URL 取用并在写入时失效。
 * 原生与脚本的路由只认实体的 format，脚本原文留到求值时再解析。
 */
@Singleton
class BookSourceManagerImpl internal constructor(
    @ApplicationContext context: Context,
    private val dao: BookSourceDao,
    @Named("source") okHttpClient: OkHttpClient,
    jsHost: JsSandboxHost? = null,
    private val parserFactory: (SourceDefinition) -> BookParser = { definition ->
        when (definition) {
            is SourceDefinition.Native -> JsoupBookParser(definition.rule, okHttpClient)
            is SourceDefinition.Script -> ScriptBookParser(definition.rawJson, okHttpClient, jsHost)
        }
    },
) : BookSourceManager {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        dao: BookSourceDao,
        @Named("source") okHttpClient: OkHttpClient,
        sandboxHost: JsSandboxHost?,
    ) : this(
        context = context,
        dao = dao,
        okHttpClient = okHttpClient,
        jsHost = sandboxHost,
    )

    companion object {
        private const val TAG = "BookSourceManager"
        private const val PREFS_NAME = "book_source_prefs"
        private const val KEY_CURRENT_SOURCE = "current_source_url"

        private const val AGGREGATE_SEARCH_CONCURRENCY = 5

        private const val DEFAULT_SOURCE_GROUP = "小说"
    }

    /** 存储和导入共享 storageJson，导出另加缩进方便用户编辑。 */
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val defaultUrlFlow = MutableStateFlow(prefs.getString(KEY_CURRENT_SOURCE, null))
    private val selection = Mutex()
    private val parserCache = SourceParserCache()

    /** 优先尝试已选行。坏原生规则跳过，脚本只在求值时解析。 */
    private fun defaultFromRows(saved: String?, rows: List<BookSourceEntity>): SourceDefinition? {
        if (saved != null) {
            rows.firstOrNull { it.enabled && it.url == saved }?.let(::toDefinition)?.let { return it }
        }
        return rows.firstNotNullOfOrNull { row ->
            if (row.enabled && row.url != saved) toDefinition(row) else null
        }
    }

    private fun persistDefaultUrl(url: String) {
        prefs.edit { putString(KEY_CURRENT_SOURCE, url) }
        defaultUrlFlow.value = url
    }

    /** 以实体列覆盖可编辑属性。脚本的展示条目只读列，不能把社区 JSON 当原生规则。 */
    private fun toItem(entity: BookSourceEntity): BookSourceItem? {
        val format = SourceFormat.fromRaw(entity.format)
        val rule = if (format == SourceFormat.NATIVE) {
            val parsed = try {
                storageJson.decodeFromString(BookSourceRule.serializer(), entity.ruleJson)
            } catch (e: Exception) {
                Logger.e(TAG, "书源规则解码失败，跳过该行（${e.javaClass.simpleName}）")
                return null
            }
            parsed.copy(
                name = entity.name,
                url = entity.url,
                enabled = entity.enabled,
                weight = entity.weight,
                group = entity.group,
            )
        } else {
            // 只取展示要用的列，其余留默认值：这条 rule 的唯一读者是管理页（名称 + 地址 + 启用开关）
            BookSourceRule(
                name = entity.name,
                url = entity.url,
                enabled = entity.enabled,
                weight = entity.weight,
                group = entity.group,
            )
        }
        return BookSourceItem(
            rule = rule,
            // 管理页要靠这一位区分「原生规则源」与「脚本源」（出身标记、导出入口的取舍）。
            // 脚本行的 rule 是上面那条分支合成的展示用空壳（见 [toRule] 为何挡下它们），
            // 所以 format 必须一起带出，否则页面就会把一条空规则当成一个正常的原生源渲染。
            format = format,
        )
    }

    // 脚本 JSON 可能被宽松解码为空规则，只能按原格式交给脚本解析器。
    private fun toRule(entity: BookSourceEntity): BookSourceRule? =
        if (SourceFormat.fromRaw(entity.format) == SourceFormat.NATIVE) toItem(entity)?.rule else null

    private fun toDefinition(entity: BookSourceEntity): SourceDefinition? =
        when (SourceFormat.fromRaw(entity.format)) {
            SourceFormat.SCRIPT -> SourceDefinition.Script(entity.ruleJson, name = entity.name, url = entity.url)
            SourceFormat.NATIVE -> toItem(entity)?.rule?.let { SourceDefinition.Native(it) }
        }

    private fun BookSourceRule.toEntity(addedAt: Long) = BookSourceEntity(
        url = url,
        name = name,
        ruleJson = storageJson.encodeToString(BookSourceRule.serializer(), this),
        enabled = enabled,
        weight = weight,
        group = group,
        format = SourceFormat.NATIVE.raw,
        addedAt = addedAt,
    )

    override suspend fun getAllSources(): List<BookSourceRule> =
        dao.getAll().mapNotNull { toRule(it) }

    /** 按原始行分派，不能走只含原生规则的 [getAllSources]。脚本行的求值失败留在解析器。 */
    override suspend fun resolveSource(sourceUrl: String): SourceBinding {
        if (sourceUrl == BookShelfEntity.LOCAL_TAG) return SourceBinding.Local
        if (sourceUrl.isBlank()) return SourceBinding.Missing(sourceUrl)
        return parserCache.resolve(sourceUrl) {
            val entity = dao.getByUrl(sourceUrl) ?: return@resolve SourceBinding.Missing(sourceUrl)
            val definition = toDefinition(entity) ?: return@resolve SourceBinding.Broken(sourceUrl)
            SourceBinding.Found(parserFactory(definition), entity.ruleVersion())
        }
    }

    /** 沿用导入时间的覆盖按规则内容区分，删除后重新导入则属于新的条目。 */
    private fun BookSourceEntity.ruleVersion(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$format:$addedAt:".toByteArray())
        return Base64.getEncoder().encodeToString(digest.digest(ruleJson.toByteArray()))
    }

    /**
     * 聚合搜索（一次搜全站）：把 [searchAcross] 声明里的编排落地——启用源清单 → 并发上限内逐源解析
     * 该页 → 按源发事件。
     *
     * 三处值得一提：
     * - **不加 [flowOn]**：解析器内部（`JsoupBookParser.searchBook`）自己就 `withContext(Dispatchers.IO)`，
     *   Room 的挂起查询也由 Room 自己的执行器承接，本流只剩「查清单 + 发事件」这点轻活；
     *   留在收集者的调度器上，测试才能用虚拟时间确定性地驱动并发编排。
     * - [parserOrThrow] 取不到 parser 时**发 Failed 而不是让整条流少一格**：清单来自 enabled 行，
     *   理论上取不到 parser 只可能是那一行的 `rule_json` 解不出来（脏行被 [toRule] 跳过），
     *   这是「这条源坏了」而不是「聚合逻辑坏了」，处置范围必须限定在它自己身上。
     * - **候选集走 [BookSourceDao.getEnabled] + [toItem]，不走规则类型化读面（[getAllSources]）**：
     *   后者经 [toRule] 按 `format` 把脚本行挡下（返回类型是 [BookSourceRule]，
     *   脚本行的 `rule_json` 硬解只会得到一条键名全对不上的空规则）。2d 起脚本源参与聚合搜索，
     *   所以这里读条目面：[toItem] 对两种出身都给真 `url`/`name`（脚本行的 rule 只是实体列合成的
     *   展示壳，聚合只取它的 url 与 name 发事件，从不拿规则字段去发请求）。
     * - 单源协程里的异常一律就地收敛（见 [searchOneSource]），[AggregateSearchEvent.AllFinished]
     *   因此永远会发——包括一条源都没有的情形。
     */
    override fun searchAcross(
        keyword: String,
        page: Int,
        skipSourceUrls: Set<String>,
    ): Flow<AggregateSearchEvent> = flow {
        val sources = dao.getEnabled().mapNotNull { toItem(it) }.filterNot { it.rule.url in skipSourceUrls }
        emitAll(
            sources.asFlow().flatMapMerge(AGGREGATE_SEARCH_CONCURRENCY) { item ->
                searchOneSource(item, keyword, page)
            }
        )
        emit(AggregateSearchEvent.AllFinished)
    }

    /**
     * 单条书源的一次解析，产 [AggregateSearchEvent.SourceStarted] → 结果或失败 → [AggregateSearchEvent.SourceFinished]。
     *
     * [kotlinx.coroutines.CancellationException] 必须先于普通 catch 原样上抛：吞掉它会让被取消的
     * 子协程继续跑到「正常结束」，表现为换关键词重搜时旧轮次还在往新结果里灌。
     *
     * 入参是 [BookSourceItem] 而不是 [BookSourceRule]：候选集现在有两种出身（见 [searchAcross]），
     * 本方法只取 `rule.url`/`rule.name` 两件——都是两种出身一致为真值的列值。
     */
    private fun searchOneSource(
        item: BookSourceItem,
        keyword: String,
        page: Int,
    ): Flow<AggregateSearchEvent> = flow {
        emit(AggregateSearchEvent.SourceStarted(item.rule.url, item.rule.name))
        try {
            // 清单里的源取不到 parser：经 parserOrThrow 折成 BookSourceNotFoundException（ADR-0045
            // 决策 2 禁止调用点各自重推四档），再由下面的 catch 按「这条源坏了」报出去、范围不外溢
            val parser = parserOrThrow(
                item.rule.url,
                detail = "聚合搜索 source=${item.rule.name}",
            )
            val books = parser.searchBook(keyword, page)
            emit(AggregateSearchEvent.SourceResult(item.rule.url, books))
            emit(AggregateSearchEvent.SourceFinished(item.rule.url, hasMore = books.isNotEmpty()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 脚本源的类型化失败（含 JS 段待沙箱、用了不支持的能力、规则 JSON 读不懂）也在此收敛为
            // 该源的 Failed——「这条源解不动」不说成「搜不到结果」，也不带走其它源
            Logger.w(TAG, "聚合搜索单源失败（${e.javaClass.simpleName}）")
            emit(AggregateSearchEvent.SourceFailed(item.rule.url, e))
            // 失败也要 Finished：UI 靠它收进度（见 AggregateSearchEvent 类注释）
            emit(AggregateSearchEvent.SourceFinished(item.rule.url, hasMore = false))
        }
    }

    override suspend fun previewImport(source: SourceDefinition): SourceImportTarget {
        val row = source.sourceUrl.takeIf { it.isNotBlank() }?.let { dao.getByUrl(it) }
        val unchanged = when (source) {
            is SourceDefinition.Native -> row?.let(::toDefinition) == source
            is SourceDefinition.Script -> row != null &&
                SourceFormat.fromRaw(row.format) == SourceFormat.SCRIPT &&
                row.ruleJson == source.rawJson &&
                row.name == source.name &&
                row.url == source.url &&
                runCatching { storageJson.decodeFromString<ScriptSourceRule>(source.rawJson) }.getOrNull()?.let { parsed ->
                    row.enabled == parsed.enabled &&
                        row.group == parsed.bookSourceGroup.ifBlank { row.group }
                } == true
        }
        return SourceImportTarget(source.sourceUrl, row?.importVersion(), unchanged)
    }

    private fun BookSourceEntity.importVersion() = SourceImportTarget.Version(
        SourceFormat.fromRaw(format), ruleVersion(), name, enabled, weight, group,
    )

    override suspend fun addSource(rule: BookSourceRule, condition: SourceImportCondition?): Result<Unit> {
        if (rule.url.isBlank()) {
            return Result.failure(IllegalArgumentException("书源 URL 为空，无法保存：${rule.name}"))
        }
        return saveSource(rule.url, condition) { existing ->
            rule.toEntity(addedAt = existing?.addedAt ?: System.currentTimeMillis())
        }
    }

    /** 原样保存脚本规则。先校验定位字段，能力警示由导入预览负责。 */
    override suspend fun addScriptSource(rawJson: String, condition: SourceImportCondition?): Result<Unit> {
        val parsed = try {
            storageJson.decodeFromString<ScriptSourceRule>(rawJson)
        } catch (e: Exception) {
            Logger.w(TAG, "脚本书源 JSON 解析失败（${e.javaClass.simpleName}）")
            return Result.failure(IllegalArgumentException("脚本书源 JSON 无法解析", e))
        }
        if (parsed.bookSourceUrl.isBlank()) {
            return Result.failure(
                IllegalArgumentException("书源 URL 为空，无法保存：${parsed.bookSourceName}")
            )
        }
        if (parsed.bookSourceName.isBlank()) {
            return Result.failure(
                IllegalArgumentException("书源名称为空，无法保存：${parsed.bookSourceUrl}")
            )
        }
        return saveSource(parsed.bookSourceUrl, condition) { existing ->
            BookSourceEntity(
                url = parsed.bookSourceUrl,
                name = parsed.bookSourceName,
                ruleJson = rawJson,
                enabled = parsed.enabled,
                weight = existing?.weight ?: 0,
                group = parsed.bookSourceGroup.ifBlank { existing?.group ?: DEFAULT_SOURCE_GROUP },
                format = SourceFormat.SCRIPT.raw,
                addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            )
        }
    }

    /** 核验预览和 REPLACE 共用同源锁。等待期间的停用、删除和重导都不能被旧预览覆盖。 */
    private suspend fun saveSource(
        url: String,
        condition: SourceImportCondition?,
        entity: (BookSourceEntity?) -> BookSourceEntity,
    ): Result<Unit> = sourceWrite("保存书源失败") {
        val updated = parserCache.write(url) {
            val current = dao.getByUrl(url)
            val updated = entity(current)
            condition?.verify(url, current?.importVersion())
            currentCoroutineContext().ensureActive()
            dao.upsert(updated)
            updated
        }
        syncDefaultAfterWrite(url, updated.enabled)
    }

    private suspend fun sourceWrite(message: String, action: suspend () -> Unit): Result<Unit> =
        try {
            Result.success(action())
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceImportConflict) {
            Result.failure(e)
        } catch (e: Exception) {
            Logger.e(TAG, "$message（${e.javaClass.simpleName}）")
            Result.failure(e)
        }

    override suspend fun getDefinition(url: String): SourceDefinition? =
        dao.getByUrl(url)?.let(::toDefinition)

    /**
     * 发现页分类入口：按 `book_source.format` 分路，原生行读 `ruleFind.kinds`、脚本行切 `exploreUrl`。
     *
     * **两种出身都先看 `enabledExplore`**（规格 §1.1 字段表与 §8.2 可见性判据）：作者关掉的是发现入口，不是整条源；
     * 返回空列表让书城不画分类胶囊，搜索/详情/目录/正文照常可用。脚本侧的同口径判断
     * 收在 [ScriptExplore.entries]，本方法不再复制一次。
     */
    override suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry> {
        if (sourceUrl.isBlank()) return emptyList()
        val entity = dao.getByUrl(sourceUrl) ?: return emptyList()
        return when (SourceFormat.fromRaw(entity.format)) {
            SourceFormat.NATIVE -> {
                val item = toItem(entity) ?: return emptyList()
                if (!item.rule.enabledExplore) return emptyList()
                item.rule.ruleFind.kinds.map { SourceExploreEntry(it.title, it.url) }
            }

            SourceFormat.SCRIPT ->
                ScriptExplore.entries(entity.ruleJson).map { SourceExploreEntry(it.title, it.urlRule) }
        }
    }

    /** 删除规则不影响藏书。重新导入同一 URL 后，原来的 tag 可再次解析。 */
    override suspend fun removeSource(url: String): Result<Unit> {
        if (url.isBlank()) return Result.failure(IllegalArgumentException("书源 URL 为空，无法删除"))
        return sourceWrite("删除书源失败") {
            val deleted = parserCache.write(url) { dao.deleteByUrl(url) }
            check(deleted > 0) { "书源不存在：$url" }
            syncDefaultAfterWrite(url, enabled = false)
        }
    }

    override suspend fun setEnabled(url: String, enabled: Boolean): Result<Unit> =
        sourceWrite("更新书源启用状态失败") {
            parserCache.write(url) { dao.setEnabled(url, enabled) }
            syncDefaultAfterWrite(url, enabled)
        }

    override suspend fun setDefaultSource(url: String): Result<Unit> =
        sourceWrite("设为默认源失败") {
            parserCache.write(url) {
                val entity = dao.getByUrl(url)
                if (entity == null || toDefinition(entity) == null) {
                    Logger.w(TAG, "忽略不存在或无法解析的默认源")
                    return@write
                }
                if (!entity.enabled) dao.setEnabled(url, true)
                selection.withLock { persistDefaultUrl(url) }
            }
        }

    /** 先按主键核对已选行，避免批量导入每一条都重读、解码整张表。 */
    private suspend fun syncDefaultAfterWrite(url: String, enabled: Boolean) {
        // 书源已提交，补记偏好失败不能误报为导入失败。
        sourceWrite("更新默认书源失败") {
            selection.withLock {
                val saved = defaultUrlFlow.value
                if (!enabled && saved != url) return@withLock
                if (saved != null && dao.getByUrl(saved)?.takeIf { it.enabled }?.let(::toDefinition) != null) {
                    return@withLock
                }
                // 没有可用源时保留上次选择，重新启用后仍能命中它。
                defaultFromRows(null, dao.getEnabled())?.let { persistDefaultUrl(it.sourceUrl) }
            }
        }
    }

    override fun observeSources(): Flow<List<BookSourceItem>> =
        dao.observeAll().map { rows -> rows.mapNotNull { toItem(it) } }
            .flowOn(Dispatchers.IO)

    override fun observeDefaultSource(): Flow<SourceDefinition?> =
        combine(defaultUrlFlow, dao.observeAll(), ::defaultFromRows)
            .flowOn(Dispatchers.IO)

    // region 导入导出（纯函数，不落库）

    override fun importFromJson(jsonStr: String): BookSourceRule? = try {
        val rule = storageJson.decodeFromString<BookSourceRule>(jsonStr)
        rule.takeIf { it.name.isNotEmpty() && it.url.isNotEmpty() }
    } catch (e: Exception) {
        Logger.e(TAG, "导入书源失败（${e.javaClass.simpleName}）")
        null
    }

    override fun exportToJson(rule: BookSourceRule): String =
        json.encodeToString(BookSourceRule.serializer(), rule)

    // endregion
}
