package com.ebook.find.repository

import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.analyze.source.bindingOrThrow
import com.ebook.common.analyze.source.parserOrThrow
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.entity.BookType
import com.xrn1997.common.util.Logger
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** 进页与切源先读同版本缓存，过期时继续拉取。下拉刷新直连网络。 */
enum class LibraryLoadPolicy {
    StaleWhileRevalidate,
    ForceNetwork,
}

/** 页面指定书源。解析器负责取数，仓库负责版本校验与缓存。 */
@Singleton
class BookSourceRepository internal constructor(
    private val sourceResolver: SourceResolver,
    private val libraryDiskCache: LibraryDiskCache,
    private val io: CoroutineDispatcher,
) {
    @Inject
    constructor(sourceResolver: SourceResolver, libraryDiskCache: LibraryDiskCache) :
        this(sourceResolver, libraryDiskCache, Dispatchers.IO)

    private val loads = ConcurrentHashMap<String, Any>()

    private companion object {
        private const val TAG = "BookSourceRepository"
        private const val LIBRARY_CACHE_TTL_MILLIS: Long = 6L * 60 * 60 * 1000
    }

    /** 先解析归属再查同版本缓存。过期缓存先上屏，下拉强刷只取网络。 */
    fun getLibraryData(sourceUrl: String, policy: LibraryLoadPolicy): Flow<LibraryEntity> = flow {
        if (sourceUrl.isBlank()) {
            emit(LibraryEntity())
            return@flow
        }
        val load = Any()
        loads[sourceUrl] = load
        try {
            val binding = sourceResolver.bindingOrThrow(sourceUrl)
            val cached = when (policy) {
                LibraryLoadPolicy.ForceNetwork -> null
                LibraryLoadPolicy.StaleWhileRevalidate -> libraryDiskCache.read(sourceUrl, binding.ruleVersion)
            }
            val noEntries = cached != null && exploreEntriesConfirmedAbsent(sourceUrl)
            if (cached != null && !noEntries) {
                emit(cached.data)
                if (System.currentTimeMillis() - cached.savedAtMillis < LIBRARY_CACHE_TTL_MILLIS) return@flow
            }

            val fresh = try {
                if (noEntries) LibraryEntity() else binding.parser.fetchLibraryData()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cached == null) throw e
                Logger.w(TAG, "书库重抓失败，继续展示过期缓存（${e.javaClass.simpleName}）")
                return@flow
            }
            commitIfCurrent(sourceUrl, load, binding.ruleVersion, fresh)
            emit(fresh)
        } finally {
            loads.remove(sourceUrl, load)
        }
    }.flowOn(io)

    /** 同源最终提交串行，网络并行。旧轮次、已删除或已经改写的规则都不能换掉现有缓存。 */
    private suspend fun commitIfCurrent(url: String, load: Any, version: String, fresh: LibraryEntity) {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (loads[url] !== load) return
        val current = try {
            sourceResolver.resolveSource(url) as? SourceBinding.Found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "无法确认当前书源版本，跳过缓存更新（${e.javaClass.simpleName}）")
            return
        }
        if (current?.ruleVersion != version) return
        loads.computeIfPresent(url) { _, latest ->
            context.ensureActive()
            if (latest === load) updateCacheAfterFetch(url, version, fresh)
            latest
        }
    }

    /** 只有确认没有发现入口才能清掉缓存，读取失败时沿用已有书目。 */
    private suspend fun exploreEntriesConfirmedAbsent(sourceUrl: String): Boolean =
        try {
            sourceResolver.getExploreEntries(sourceUrl).isEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "发现入口预检失败，继续按缓存/解析器路径处置（${e.javaClass.simpleName}）")
            false
        }

    /** 无入口时清空。分类存在却全空可能是解析失败，保留旧缓存供下次重试。 */
    private fun updateCacheAfterFetch(sourceUrl: String, version: String, entity: LibraryEntity) {
        val kindBooks = entity.kindBooks
        if (kindBooks == null) {
            libraryDiskCache.remove(sourceUrl)
            return
        }
        if (kindBooks.any { it.books.isNotEmpty() }) {
            libraryDiskCache.write(sourceUrl, entity, ruleVersion = version)
        }
    }

    /** 保留脚本源的 URL 规则串，交给解析器按页展开。 */
    suspend fun getBookTypeList(sourceUrl: String): List<BookType> =
        sourceResolver.getExploreEntries(sourceUrl)
            .filter { it.title.isNotBlank() }
            .map { BookType(it.title, it.url) }

    /** 未选源时展示空列表。已选源失效时向页面报告失效原因。 */
    suspend fun getKindBook(sourceUrl: String, url: String, page: Int): List<SearchBookEntity> =
        withContext(io) {
            if (sourceUrl.isBlank()) return@withContext emptyList()
            sourceResolver.parserOrThrow(sourceUrl).getKindBook(url, page)
        }
}
