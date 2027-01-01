package com.ebook.common.repository

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.analyze.local.ChapterReader
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.analyze.source.parserOrThrow
import com.ebook.common.domain.CommentKey
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.common.text.TextNormalizer
import com.ebook.db.dao.BookGroupDao
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 书架、正文、目录同步和评论键共用事务与事件流。调用方按需注入对应接口（ADR-0055）。 */
@Singleton
class BookRepository @Inject constructor(
    private val bookShelfDao: BookShelfDao,
    private val bookInfoDao: BookInfoDao,
    private val chapterListDao: ChapterListDao,
    private val bookGroupDao: BookGroupDao,
    downloadChapterDao: DownloadChapterDao,
    private val chapterReaders: @JvmSuppressWildcards Map<BookFormat, ChapterReader>,
    private val sourceResolver: SourceResolver,
    private val bookStore: BookStore,
    private val contentCache: ChapterContentCache,
    private val transactions: WriteTransactionRunner,
) : ShelfRepository, ContentReader, ChapterTocSync, CommentKeys {
    private val _bookShelfEvents = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 64)
    override val bookShelfEvents: SharedFlow<BookShelfEvent> = _bookShelfEvents.asSharedFlow()

    /** 「一个书架条目」的四表写入、事务边界与提交后事件，见 [ShelfEntryStore]。 */
    private val shelfEntryStore = ShelfEntryStore(
        bookShelfDao = bookShelfDao,
        bookInfoDao = bookInfoDao,
        chapterListDao = chapterListDao,
        bookGroupDao = bookGroupDao,
        downloads = downloadChapterDao,
        transactions = transactions,
        events = _bookShelfEvents,
        startNetworkEntry = bookStore::startNetworkEntry,
    )

    private val entryFetcher = ShelfEntryFetcher(sourceResolver)

    override suspend fun findOriginalUrl(format: String, sha256: String) =
        bookShelfDao.originalUrls(format, sha256).singleOrNull()

    override suspend fun findImportMatches(commentKey: String) = bookGroupDao.findImportMatches(commentKey)

    override fun observeShelfUrls() = bookShelfDao.observeUrls().map { it.toSet() }.distinctUntilChanged()

    override fun observeShelfStats() = bookShelfDao.observeStats()

    override fun observeBookShelf(): Flow<List<BookShelfEntity>> =
        bookShelfDao.observeMetadata().map { rows ->
            rows.mapNotNull { row -> row.info?.let { row.bookShelf.copy(bookInfo = it) } }
        }

    override suspend fun getShelfSummaries(): List<BookShelfSummary> = withContext(Dispatchers.IO) {
        bookShelfDao.summaries().filter { row ->
            if (row.name == null) shelfEntryStore.deleteOrphan(row.noteUrl)
            row.name != null
        }
    }

    override suspend fun getBookByUrl(noteUrl: String) = bookShelfDao.getBookByUrl(noteUrl)

    override suspend fun findEntryUrl(entryId: String) = bookShelfDao.findEntryUrl(entryId)

    override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity? = withContext(Dispatchers.IO) {
        bookShelfDao.getBookFullInfoByUrl(noteUrl)?.let { row ->
            // @Relation 不保证顺序。进度指向排序后的列表位置。
            row.bookShelf.copy(bookInfo = row.info, chapterList = row.chapters.sortedBy { it.durChapterIndex })
        }
    }

    override suspend fun saveProgress(bookShelf: BookShelfEntity) = shelfEntryStore.saveProgress(bookShelf)

    override suspend fun addToShelf(bookShelf: BookShelfEntity) = withContext(Dispatchers.IO) {
        bookStore.changeLibrary { shelfEntryStore.add(bookShelf) }
    }

    override suspend fun removeFromShelf(
        bookShelf: BookShelfEntity,
        replacement: ImportReplacement?,
    ) {
        val removed = bookShelf.copy()
        val target = replacement?.copy(book = replacement.book.copy())
        withContext(Dispatchers.IO) {
            bookStore.changeLibrary {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val deleted = shelfEntryStore.remove(removed, target)
                    if (!deleted) return@withContext
                    bookStore.deleteBook(BookLocation(removed.noteUrl, resolveFormat(removed), removed.tag))
                    contentCache.invalidateBook(removed.noteUrl)
                }
            }
        }
    }

    /** 网络读取在事务外。提前发现目标冲突可省一次解析，最终归属由写事务重新确认。 */
    override suspend fun switchSource(
        oldShelf: BookShelfEntity,
        newBook: SearchBookEntity,
    ): Result<BookShelfEntity> {
        val previous = oldShelf.copy()
        return try {
            require(previous.tag != BookShelfEntity.LOCAL_TAG) { "本地书没有可换的书源" }
            require(newBook.noteUrl != previous.noteUrl) { "换源目标与当前条目相同" }
            if (bookShelfDao.getBookByUrl(newBook.noteUrl) != null) {
                throw BookAlreadyOnShelfException(newBook.noteUrl)
            }
            val parsed = entryFetcher.fetch(newBook)
            check(parsed.chapterList.isNotEmpty()) { "换源目标没有可读章节" }
            val replacement = parsed.copy(
                durChapter = previous.durChapter.coerceIn(parsed.chapterList.indices),
                durChapterPage = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN,
                finalDate = previous.finalDate,
            )
            bookStore.changeLibrary {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val stored = shelfEntryStore.replaceRows(replacement, previous)
                    // 旧文件保留到对账，切回时仍可复用，迟到的加载不能再提交。
                    if (previous.entryId.isNotEmpty()) {
                        bookStore.invalidateNetwork(previous.noteUrl)
                        contentCache.invalidateBook(previous.noteUrl)
                    }
                    Result.success(stored)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun loadChapter(
        bookShelf: BookShelfEntity,
        index: Int,
        title: String,
        chapterContentRef: String,
    ): ChapterContent? {
        val ref = chapterContentRef.ifEmpty {
            bookShelf.chapterList.firstOrNull { it.durChapterIndex == index }?.contentRef
                ?: bookStore.chapterRef(bookShelf.noteUrl, index)
        }
        return readChapter(bookShelf, ChapterEntry(index, title, ref))
    }

    override suspend fun refreshChapter(bookShelf: BookShelfEntity, index: Int, chapterContentRef: String) {
        if (bookShelf.tag == BookShelfEntity.LOCAL_TAG) return
        val row = if (chapterContentRef.isNotEmpty()) {
            bookShelf.chapterList.firstOrNull { it.durChapterIndex == index && it.contentRef == chapterContentRef }
                ?: bookShelf.chapterList.firstOrNull { it.contentRef == chapterContentRef }
        } else {
            bookShelf.chapterList.firstOrNull { it.durChapterIndex == index }
        } ?: throw NoSuchElementException("章节不存在：index=$index")
        val entry = ChapterEntry(row.durChapterIndex, row.durChapterName, row.contentRef, forceRefresh = true)
        checkNotNull(readChapter(bookShelf, entry)) { "未能刷新章节正文" }
    }

    private suspend fun readChapter(shelf: BookShelfEntity, entry: ChapterEntry): ChapterContent? {
        val location = BookLocation(
            shelf.noteUrl, resolveFormat(shelf), shelf.tag, allowLegacyCache = shelf.entryId.isNotEmpty(),
        )
        val reader = chapterReaders[location.format] ?: return null
        val cacheKey = bookStore.cacheKey(location, entry.index, entry.contentRef)
        return contentCache.getOrLoad(cacheKey, entry.forceRefresh) {
            val content = reader.readChapter(entry, location)
            // 旧 TXT 有时把首行标题前的 BOM 单独切成一章。只在阅读时把它显示为扉页。
            val lines = if (location.format == BookFormat.TXT && entry.index == 0 &&
                content.paragraphs.singleOrNull() == "\uFEFF"
            ) {
                listOf(shelf.bookInfo?.name?.takeIf(String::isNotBlank) ?: entry.title)
            } else content.paragraphs
            val paragraphs = TextNormalizer.cleanParagraphs(lines)
            if (paragraphs.isEmpty()) null else content.copy(paragraphs = paragraphs)
        }
    }

    /** 重抓只追加末章以后的新行，保留既有序号和用户删章留下的空位。 */
    override suspend fun syncChaptersFromSource(
        bookShelf: BookShelfEntity,
        force: Boolean,
    ): ChapterSyncResult {
        if (bookShelf.tag == BookShelfEntity.LOCAL_TAG) return ChapterSyncResult.NotNetworkBook

        // 解析器原地填充目录。解析用独立的元数据，提交用请求发起时的条目身份。
        val owner = bookShelf.copy(bookInfo = null, chapterList = emptyList())
        val info = bookShelf.bookInfo?.copy(chapterList = emptyList())
        return try {
            if (!force) {
                val checked = bookInfoDao.getBookInfoByUrl(owner.noteUrl)?.finalRefreshData ?: 0L
                if (!isTocCheckDue(checked, System.currentTimeMillis())) return ChapterSyncResult.Throttled
            }
            val parser = sourceResolver.parserOrThrow(owner.tag, detail = "目录重抓 noteUrl=${owner.noteUrl}")
            val remote = parser.getChapterList(owner.copy(bookInfo = info)).data.chapterList
            withContext(Dispatchers.IO) { shelfEntryStore.appendRemote(owner, remote) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChapterSyncResult.Failed(e)
        }
    }

    override suspend fun syncAndReadGrowth(bookShelf: BookShelfEntity): BookShelfEntity? {
        syncChaptersFromSource(bookShelf)
        // 末章翻页也会触发检查。限频时仍可接住详情页提交的新章，无增长则免读整份目录。
        if (chapterListDao.countForBook(bookShelf.noteUrl) <= bookShelf.chapterList.size) return null
        return getBookWithDetails(bookShelf.noteUrl)
    }

    /**
     * 解析书架的 BookFormat：本地书按 bookFormat 列（缺省 TXT），网络书固定 NETWORK。
     */
    private fun resolveFormat(bookShelf: BookShelfEntity): BookFormat {
        if (bookShelf.tag != BookShelfEntity.LOCAL_TAG) return BookFormat.NETWORK
        val rawFormat = bookShelf.bookFormat
        return if (rawFormat == null) {
            BookFormat.TXT
        } else {
            runCatching { BookFormat.valueOf(rawFormat) }.getOrDefault(BookFormat.TXT)
        }
    }

    override suspend fun getBookMatch(noteUrl: String) = shelfEntryStore.getBookMatch(noteUrl)

    override suspend fun splitBook(expected: BookMatch, key: String) = shelfEntryStore.splitBook(expected, key)

    override suspend fun updateMatchMeta(expected: BookMatch, name: String, author: String) =
        shelfEntryStore.updateMatchMeta(expected, name, author)

    /** 导入时只补同名序列的尾部。先验证并暂存正文，提交目录后才清理来源。 */
    override suspend fun mergeTailChapters(source: BookShelfEntity, target: BookShelfEntity): ImportMergeResult {
        val from = source.copy(chapterList = emptyList(), bookInfo = null)
        val into = target.copy(chapterList = emptyList(), bookInfo = null)
        return withContext(Dispatchers.IO) {
            bookStore.changeLibrary { mergeLocalBooks(from, into) }
        }
    }

    private suspend fun mergeLocalBooks(from: BookShelfEntity, into: BookShelfEntity): ImportMergeResult {
        val newNoteUrl = from.noteUrl
        val oldNoteUrl = into.noteUrl
        if (newNoteUrl == oldNoteUrl) return ImportMergeResult.Diverged
        val old = getBookWithDetails(oldNoteUrl)?.takeIf { it.entryId == into.entryId }
            ?: return ImportMergeResult.EntryMissing
        val source = getBookWithDetails(newNoteUrl)?.takeIf { it.entryId == from.entryId }
            ?: return ImportMergeResult.EntryMissing
        if (old.tag != BookShelfEntity.LOCAL_TAG || source.tag != BookShelfEntity.LOCAL_TAG) {
            return ImportMergeResult.TargetNotLocal
        }
        if (source.originalSha256 == null || source.originalSha256 != from.originalSha256) {
            return ImportMergeResult.Protected
        }
        val prefix = old.chapterList
        if (prefix.isEmpty() || prefix.size > source.chapterList.size || prefix.indices.any { i ->
                CommentKey.normalize(prefix[i].durChapterName) != CommentKey.normalize(source.chapterList[i].durChapterName)
            }
        ) return ImportMergeResult.Diverged

        val target = BookLocation(oldNoteUrl, resolveFormat(old), old.tag)
        val origin = BookLocation(newNoteUrl, resolveFormat(source), source.tag)
        for (chapter in prefix) {
            currentCoroutineContext().ensureActive()
            bookStore.requireChapter(target, chapter.durChapterIndex, chapter.contentRef)
        }
        val staging = bookStore.beginImport(oldNoteUrl)
        val tail = try {
            var index = prefix.maxOf { it.durChapterIndex }
            val rows = source.chapterList.drop(prefix.size).map { chapter ->
                currentCoroutineContext().ensureActive()
                val text = bookStore.requireChapter(origin, chapter.durChapterIndex, chapter.contentRef)
                index = Math.incrementExact(index)
                bookStore.writeChapterRaw(staging, index, text)
                chapter.copy(
                    noteUrl = oldNoteUrl, tag = old.tag,
                    durChapterIndex = index, contentRef = bookStore.chapterRef(oldNoteUrl, index),
                )
            }
            val merged = bookStore.publishChapters(staging, target, rows.map { it.durChapterIndex }) {
                shelfEntryStore.appendTailAndRemove(old, source, rows)
            }
            if (!merged) return ImportMergeResult.Protected
            rows
        } finally {
            bookStore.abortImport(staging)
        }
        bookStore.deleteBook(origin)
        contentCache.invalidateBook(newNoteUrl)
        contentCache.invalidateBook(oldNoteUrl)
        return ImportMergeResult.Merged(tail.size)
    }

    /** 启动时修复可确认归属的历史评论键，回收导入残留与无主目录。 */
    suspend fun reconcileContentStore() = withContext(Dispatchers.IO) {
        shelfEntryStore.repairPrimaryKeys()
        bookStore.reconcile { bookShelfDao.allUrls() }
    }

}

/**
 * 书架事件定义
 */
sealed class BookShelfEvent {
    /** 书籍添加到书架 */
    data class Added(val bookShelf: BookShelfEntity) : BookShelfEvent()

    /** 书籍从书架移除 */
    data class Removed(val bookShelf: BookShelfEntity) : BookShelfEvent()

    /** 阅读进度更新 */
    data class ProgressUpdated(val bookShelf: BookShelfEntity) : BookShelfEvent()

    /** 匹配名或作者已校准，书架需重读条目，即使归一化后的评论键没变。 */
    data class MatchMetaUpdated(val noteUrl: String) : BookShelfEvent()

    /**
     * 目录追加了新章（章节正文并未下载，只是目录变长）。
     *
     * 不复用 [ProgressUpdated]：动的是目录而不是阅读进度，混在一起消费方就没法区分
     * 「该重查目录」和「只是进度变了」。
     *
     * 目录判定为分叉时**不发本事件**：数据库一行未动，发了等于让消费方去重查一个没变的东西。
     */
    data class ChaptersUpdated(val bookShelf: BookShelfEntity) : BookShelfEvent()
}

sealed class ImportMergeResult {
    /** 补章成功：新条目已并入旧条目并退场，[appendedChapters] 可以为 0（两份内容等价） */
    data class Merged(val appendedChapters: Int) : ImportMergeResult()

    /** 旧条目不是本地书：正文不在本机文件里，没有可补的章节，两本继续共存 */
    data object TargetNotLocal : ImportMergeResult()

    /** 归一化章名序列分叉：切分规则不一致，按位置补章会错位，整笔放弃（两本共存） */
    data object Diverged : ImportMergeResult()

    /** 任一条目已不在书架上（用户在弹窗期间手动删除，或导入本身没落库） */
    data object EntryMissing : ImportMergeResult()

    /** 来源已有独立阅读记录、校准或评论关联，保留两本。 */
    data object Protected : ImportMergeResult()
}

/** 只在追加成功、没有新章或确定分叉时记录检查时间。 */
sealed class ChapterSyncResult {
    /** 仅含新增的章节。显示完整目录时回读 [BookRepository.getBookWithDetails]。 */
    data class Appended(val appended: List<ChapterListEntity>) : ChapterSyncResult()

    /** 远端在本地末章之后没有新章 */
    data object UpToDate : ChapterSyncResult()

    /** 目录结构分叉，本地未作任何改动，需要用户处置（换源或重新导入） */
    data object Diverged : ChapterSyncResult()

    /** 限频窗口内，未发任何网络请求 */
    data object Throttled : ChapterSyncResult()

    /** 本地书没有「远端目录」这回事 */
    data object NotNetworkBook : ChapterSyncResult()

    /** 请求期间条目已被删除、换源或重新加入，不写目录和检查时间。 */
    data object StaleEntry : ChapterSyncResult()

    /** 检查失败，不更新限频时间，允许下次重试。 */
    data class Failed(val cause: Throwable) : ChapterSyncResult()
}

/** 首次检查和刚好到期时都允许重抓目录。 */
internal fun isTocCheckDue(
    lastMillis: Long,
    nowMillis: Long,
    intervalMillis: Long = BookShelfEntity.REFRESH_TIME,
): Boolean = lastMillis == 0L || nowMillis - lastMillis >= intervalMillis

/** 同一书架地址不能同时绑定两个来源。 */
class BookAlreadyOnShelfException(val noteUrl: String) : IllegalStateException("该条目已在书架上")
