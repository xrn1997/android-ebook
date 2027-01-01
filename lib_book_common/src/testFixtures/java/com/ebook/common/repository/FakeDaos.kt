package com.ebook.common.repository

import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.BookGroupDao
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.dao.DownloadSlot
import com.ebook.db.dao.DownloadSummary
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.BookShelfMetadata
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.ChapterAddress
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.db.entity.ImportMatch
import com.ebook.db.entity.PausedBookEntity
import com.ebook.db.entity.ShelfStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** 五个 DAO 共享同一组数据。 */
class FakeDaos {
    val info = FakeBookInfoDao()
    val chapter = FakeChapterListDao()
    val shelf = FakeBookShelfDao(chapter, info)
    val group = FakeBookGroupDao(shelf)
    val download = FakeDownloadChapterDao()
}

class FakeBookShelfDao(
    private val chapters: ChapterListDao = FakeChapterListDao(),
    private val info: BookInfoDao = FakeBookInfoDao(),
) : BookShelfDao {
    private val shelfByNoteUrl = linkedMapOf<String, BookShelfEntity>()

    /** 构造关联读取后元数据变动的场景。 */
    val fullInfoSeed = mutableListOf<BookShelfFullInfo>()
    val deletedUrls = mutableListOf<String>()

    private suspend fun metadata(): List<BookShelfMetadata> =
        if (fullInfoSeed.isNotEmpty()) fullInfoSeed.map { BookShelfMetadata(it.bookShelf, it.info) }
        else getAllBooks().map { BookShelfMetadata(it, info.getBookInfoByUrl(it.noteUrl)) }

    override fun observeUrls() = observeMetadata().map { rows ->
        rows.mapNotNull { row -> row.info?.let { row.bookShelf.noteUrl } }
    }

    override fun observeMetadata() = flow { emit(metadata()) }

    override fun observeStats() = observeMetadata().map { list ->
        val names = list.mapNotNull { it.info?.name }
        ShelfStats(names.size, names.firstOrNull())
    }

    override suspend fun shelfRows() = metadata().map { (shelf, info) ->
        val url = shelf.noteUrl
        BookShelfSummary(
            url, shelf.entryId, info?.name, info?.author, info?.coverUrl, shelf.durChapter,
            chapters.countForBook(url), titleAt(url, shelf.durChapter),
        )
    }

    override suspend fun titleAt(noteUrl: String, position: Int): String? =
        chapters.getChaptersForBook(noteUrl).getOrNull(position)?.durChapterName

    override suspend fun getBookFullInfoByUrl(noteUrl: String): BookShelfFullInfo? =
        fullInfoSeed.firstOrNull { it.bookShelf.noteUrl == noteUrl }
            ?: getBookByUrl(noteUrl)?.let { row ->
                BookShelfFullInfo(row, info.getBookInfoByUrl(noteUrl), chapters.getChaptersForBook(noteUrl))
            }

    override suspend fun allUrls() = shelfByNoteUrl.keys.toList()

    override suspend fun findEntryUrl(entryId: String) =
        shelfByNoteUrl.values.firstOrNull { it.entryId.isNotEmpty() && it.entryId == entryId }?.noteUrl

    override suspend fun originalUrls(format: String, sha256: String) = shelfByNoteUrl.values.filter {
        it.tag == BookShelfEntity.LOCAL_TAG && it.bookFormat == format && it.originalSha256 == sha256
    }.map { it.noteUrl }

    internal fun getAllBooks() = shelfByNoteUrl.values.sortedByDescending { it.finalDate }

    override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity? = shelfByNoteUrl[noteUrl]?.copy()

    override suspend fun insert(bookShelf: BookShelfEntity) {
        shelfByNoteUrl[bookShelf.noteUrl] = bookShelf.copy(bookInfo = null, chapterList = emptyList())
    }

    override suspend fun insertAll(books: List<BookShelfEntity>) = books.forEach { insert(it) }

    override suspend fun bindOriginal(
        noteUrl: String, entryId: String, format: String, chapterCount: Int, sha256: String,
    ): Int {
        val row = shelfByNoteUrl[noteUrl] ?: return 0
        if (row.entryId != entryId || chapters.countForBook(noteUrl) != chapterCount) return 0
        if (row.tag != BookShelfEntity.LOCAL_TAG || row.bookFormat != format || row.originalSha256 != null) return 0
        shelfByNoteUrl[noteUrl] = row.copy(originalSha256 = sha256)
        return 1
    }

    override suspend fun updateProgress(
        noteUrl: String, entryId: String, chapter: Int, page: Int, finalDate: Long,
        progressRef: String?, offset: Int?, context: String?,
    ): Int {
        val row = shelfByNoteUrl[noteUrl] ?: return 0
        if (row.entryId != entryId) return 0
        shelfByNoteUrl[noteUrl] = row.copy(
            durChapter = chapter, durChapterPage = page, finalDate = finalDate,
            progressRef = progressRef, progressOffset = offset, progressContext = context,
        )
        return 1
    }

    override suspend fun updateMatchMeta(noteUrl: String, name: String, author: String): Int {
        val row = shelfByNoteUrl[noteUrl] ?: return 0
        shelfByNoteUrl[noteUrl] = row.copy(matchName = name, matchAuthor = author)
        return 1
    }

    override suspend fun delete(bookShelf: BookShelfEntity) {
        shelfByNoteUrl.remove(bookShelf.noteUrl)
    }

    override suspend fun deleteByUrl(noteUrl: String) {
        shelfByNoteUrl.remove(noteUrl)
        deletedUrls.add(noteUrl)
    }

    /** 返回当前内存中的所有行，供测试断言 */
    fun storedValues(): List<BookShelfEntity> = shelfByNoteUrl.values.toList()
}

class FakeBookInfoDao : BookInfoDao {
    private val infoByNoteUrl = linkedMapOf<String, BookInfoEntity>()

    override suspend fun getBookInfoByUrl(noteUrl: String): BookInfoEntity? = infoByNoteUrl[noteUrl]
    override suspend fun insert(bookInfo: BookInfoEntity) {
        infoByNoteUrl[bookInfo.noteUrl] = bookInfo
    }

    /**
     * 语义对齐真 DAO 的定向 UPDATE：只改 `finalRefreshData` 一个字段，其余逐字不变，
     * 行不存在时静默不写。假件若整行覆盖，「写时间戳会不会抹掉书名」这条回归就测不出来了
     * （那条断言由 `lib_ebook_db` 的 BookInfoDaoTest 在真实 SQL 上锁）。
     */
    override suspend fun setFinalRefreshData(noteUrl: String, timestamp: Long) {
        infoByNoteUrl[noteUrl]?.let { it.finalRefreshData = timestamp }
    }

    override suspend fun deleteByUrl(noteUrl: String) {
        infoByNoteUrl.remove(noteUrl)
    }

    fun storedValues(): List<BookInfoEntity> = infoByNoteUrl.values.toList()
}

class FakeChapterListDao : ChapterListDao {
    private val chapterByUrl = linkedMapOf<Pair<String, String>, ChapterListEntity>()

    override suspend fun getChaptersForBook(bookNoteUrl: String): List<ChapterListEntity> =
        chapterByUrl.values.filter { it.noteUrl == bookNoteUrl }.sortedBy { it.durChapterIndex }

    override suspend fun addresses(noteUrl: String) =
        getChaptersForBook(noteUrl).map { ChapterAddress(it.durChapterIndex, it.contentRef) }

    override suspend fun countForBook(bookNoteUrl: String): Int =
        chapterByUrl.values.count { it.noteUrl == bookNoteUrl }

    override suspend fun insertAll(chapters: List<ChapterListEntity>) {
        chapters.forEach { chapterByUrl[it.noteUrl to it.contentRef] = it }
    }

    override suspend fun deleteChaptersForBook(bookNoteUrl: String) {
        chapterByUrl.entries.removeAll { it.value.noteUrl == bookNoteUrl }
    }

    fun storedValues(): List<ChapterListEntity> = chapterByUrl.values.toList()
}

class FakeBookGroupDao(private val shelf: FakeBookShelfDao) : BookGroupDao {
    private val rows = linkedMapOf<String, BookGroupEntity>() // key = "commentKey|noteUrl"

    override suspend fun insert(row: BookGroupEntity) {
        rows["${row.commentKey}|${row.noteUrl}"] = row
    }

    override suspend fun deleteFor(noteUrl: String) {
        rows.entries.removeAll { it.value.noteUrl == noteUrl }
    }

    override suspend fun findImportMatches(commentKey: String) = shelf.getAllBooks().mapNotNull { book ->
        if (rows["$commentKey|${book.noteUrl}"]?.isPrimary != true) return@mapNotNull null
        val info = shelf.getBookFullInfoByUrl(book.noteUrl)?.info ?: return@mapNotNull null
        ImportMatch(book.noteUrl, info.name, info.author, book.tag == BookShelfEntity.LOCAL_TAG, book.entryId)
    }

    override suspend fun booksNeedingKeyRepair(): List<String> =
        shelf.allUrls().filter { url ->
            val keys = getAllForNoteUrl(url)
            keys.isEmpty() || keys.count { it.isPrimary } > 1
        }

    override suspend fun getAllForNoteUrl(noteUrl: String): List<BookGroupEntity> =
        rows.values.filter { it.noteUrl == noteUrl }

    override suspend fun deleteSpecific(noteUrl: String, commentKey: String) {
        val key = "$commentKey|$noteUrl"
        if (rows[key]?.isPrimary == false) rows.remove(key)
    }

    override suspend fun clearPrimary(noteUrl: String) {
        rows.entries.filter { it.value.noteUrl == noteUrl }.forEach {
            it.value.isPrimary = false
        }
    }

    override suspend fun addSecondary(row: BookGroupEntity) {
        val key = "${row.commentKey}|${row.noteUrl}"
        if (key !in rows) {
            rows[key] = row.copy(isPrimary = false)
        }
    }

    fun storedValues(): List<BookGroupEntity> = rows.values.toList()
}

/** 只模拟按书移除和任务写入。选取任务、批量入队等跨表行为由 Room 用例验证。 */
class FakeDownloadChapterDao : DownloadChapterDao {
    private val rows = linkedMapOf<Long, DownloadChapterEntity>()
    private var nextId = 1L

    /** 剩余任务数的响应式镜像：每次写表都推一次，与 Room 的失效追踪同构 */
    private val remaining = MutableStateFlow(0)

    // 依赖跨表查询的下载策略由 DownloadBatchTest 用真实 Room 覆盖。
    override suspend fun slots(noteUrl: String, entryId: String, urls: List<String>): List<DownloadSlot> = unsupported()
    override suspend fun nextTask(): DownloadChapterEntity? = unsupported()
    override suspend fun hasQueue(noteUrl: String, tag: String, entryId: String): Boolean = unsupported()
    override suspend fun isCurrent(id: Long, forceRefresh: Boolean) = rows[id]?.forceRefresh == forceRefresh
    override suspend fun deleteOrphans(): Unit = unsupported()
    private fun unsupported(): Nothing = error("跨表下载查询请使用 Room")

    override suspend fun getByNoteUrl(noteUrl: String): List<DownloadChapterEntity> = sortedFor(noteUrl)

    override suspend fun summaries(activeId: Long?): List<DownloadSummary> = unsupported()

    private val paused = linkedSetOf<String>()
    override suspend fun pause(book: PausedBookEntity) { paused += book.noteUrl }
    override suspend fun resume(noteUrl: String) { paused -= noteUrl }
    override suspend fun pausedBooks() = paused.toList()
    override suspend fun clearPauses() = paused.clear()
    override suspend fun deleteOrphanPauses(): Unit = unsupported()

    override suspend fun deleteTasks(noteUrl: String) {
        rows.entries.removeAll { it.value.noteUrl == noteUrl }
        publish()
    }

    override suspend fun count(): Int = rows.size

    override fun observeRemainingCount(): Flow<Int> = remaining

    override suspend fun insert(chapter: DownloadChapterEntity) {
        // 唯一索引 REPLACE：同 dur_chapter_url 的旧行先删掉再插新行
        rows.entries.removeAll { it.value.noteUrl == chapter.noteUrl && it.value.durChapterUrl == chapter.durChapterUrl }
        val id = if (chapter.id == 0L) nextId++ else chapter.id.also { nextId = maxOf(nextId, it + 1) }
        rows[id] = chapter.copy(id = id)
        publish()
    }

    override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = chapters.forEach { insert(it) }

    override suspend fun deleteIfCurrent(id: Long, forceRefresh: Boolean): Int {
        if (!isCurrent(id, forceRefresh)) return 0
        rows.remove(id)
        publish()
        return 1
    }

    override suspend fun clearAll() {
        rows.clear()
        publish()
    }

    private fun sortedFor(noteUrl: String) =
        rows.values.filter { it.noteUrl == noteUrl }.sortedBy { it.durChapterIndex }

    /** 供测试断言「某本书名下还剩几行任务」——真 DAO 侧对应的判据是 `note_url` 索引上的 COUNT */
    fun countFor(noteUrl: String): Int = rows.values.count { it.noteUrl == noteUrl }

    fun storedValues(): List<DownloadChapterEntity> = rows.values.toList()

    private fun publish() {
        remaining.value = rows.size
    }
}

/**
 * 直接执行 block 的 [WriteTransactionRunner]：纯 JVM 测试里没有 Room 事务，
 * 只需要接缝能跑通（需要计数的用例另用 `ImmediateTransactionRunner`）。
 */
object DirectTransactionRunner : WriteTransactionRunner {
    override suspend fun <R> run(block: suspend () -> R): R = block()
}
