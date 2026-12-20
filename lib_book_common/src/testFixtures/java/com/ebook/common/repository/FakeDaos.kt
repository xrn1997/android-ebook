package com.ebook.common.repository

import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.BookGroupDao
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 手写 Fake DAO 工厂：把 5 个 Fake DAO 实例绑在一起，测试 setUp 里一行 `val daos = FakeDaos()` 即可。
 *
 * 从 `BookRepositoryTest` 抽出是因为 `LocalContentReadTest` 也需要同一套 Fake——
 * 多个测试文件共享时，`private class` 不可见，改成 `internal class` 放在独立文件里最干净。
 */
class FakeDaos {
    val shelf = FakeBookShelfDao()
    val info = FakeBookInfoDao()
    val chapter = FakeChapterListDao()
    val group = FakeBookGroupDao()
    val download = FakeDownloadChapterDao()
}

class FakeBookShelfDao : BookShelfDao {
    private val shelfByNoteUrl = linkedMapOf<String, BookShelfEntity>()

    /** 测试直接播种 getAllBooksFullInfo 的返回，用于构造关联/孤立场景 */
    val fullInfoSeed = mutableListOf<BookShelfFullInfo>()

    /** getAllBooksFullInfoFlow 的可控数据源 */
    val fullInfoFlow = MutableStateFlow<List<BookShelfFullInfo>>(emptyList())

    /** 记录被 deleteByUrl 删除的 noteUrl，供断言孤立清理 */
    val deletedUrls = mutableListOf<String>()

    override suspend fun getAllBooksFullInfo(): List<BookShelfFullInfo> = fullInfoSeed.toList()
    override fun getAllBooksFullInfoFlow(): Flow<List<BookShelfFullInfo>> = fullInfoFlow
    override suspend fun getBookFullInfoByUrl(noteUrl: String): BookShelfFullInfo? =
        fullInfoSeed.firstOrNull { it.bookShelf.noteUrl == noteUrl }

    override suspend fun getAllBooks(): List<BookShelfEntity> =
        shelfByNoteUrl.values.sortedByDescending { it.finalDate }

    override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity? = shelfByNoteUrl[noteUrl]

    override suspend fun insert(bookShelf: BookShelfEntity) {
        shelfByNoteUrl[bookShelf.noteUrl] = bookShelf
    }

    override suspend fun insertAll(books: List<BookShelfEntity>) = books.forEach { insert(it) }

    override suspend fun bindOriginal(
        noteUrl: String, format: String, chapterCount: Int, sha256: String,
    ): Int {
        val row = shelfByNoteUrl[noteUrl] ?: return 0
        if (row.tag != BookShelfEntity.LOCAL_TAG || row.bookFormat != format || row.originalSha256 != null) return 0
        shelfByNoteUrl[noteUrl] = row.copy(originalSha256 = sha256)
        return 1
    }

    override suspend fun updateProgress(
        noteUrl: String, chapter: Int, page: Int, finalDate: Long,
        progressRef: String?, offset: Int?, context: String?,
    ): Int {
        val row = shelfByNoteUrl[noteUrl] ?: return 0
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
    private val chapterByUrl = linkedMapOf<String, ChapterListEntity>() // key = content_ref（主键）

    override suspend fun getChaptersForBook(bookNoteUrl: String): List<ChapterListEntity> =
        chapterByUrl.values.filter { it.noteUrl == bookNoteUrl }.sortedBy { it.durChapterIndex }

    // 与真 DAO 的 COUNT(*) WHERE note_url 同口径：数的是主键去重后的行数
    override suspend fun countForBook(bookNoteUrl: String): Int =
        chapterByUrl.values.count { it.noteUrl == bookNoteUrl }

    override suspend fun getChapterByUrl(chapterUrl: String): ChapterListEntity? = chapterByUrl[chapterUrl]

    override suspend fun insertAll(chapters: List<ChapterListEntity>) {
        chapters.forEach { chapterByUrl[it.contentRef] = it }
    }

    override suspend fun deleteChaptersForBook(bookNoteUrl: String) {
        chapterByUrl.entries.removeAll { it.value.noteUrl == bookNoteUrl }
    }

    fun storedValues(): List<ChapterListEntity> = chapterByUrl.values.toList()
}

/**
 * [BookGroupDao] 的内存实现。M2 扩展了合并/拆分/切主键方法。
 */
class FakeBookGroupDao : BookGroupDao {
    private val rows = linkedMapOf<String, BookGroupEntity>() // key = "commentKey|noteUrl"

    override suspend fun insert(row: BookGroupEntity) {
        rows["${row.commentKey}|${row.noteUrl}"] = row
    }

    override suspend fun deleteFor(noteUrl: String) {
        rows.entries.removeAll { it.value.noteUrl == noteUrl }
    }

    override suspend fun getKeysForNoteUrl(noteUrl: String): List<String> =
        rows.values.filter { it.noteUrl == noteUrl }.map { it.commentKey }

    override suspend fun getPrimaryForNoteUrl(noteUrl: String): String? =
        rows.values.firstOrNull { it.noteUrl == noteUrl && it.isPrimary }?.commentKey

    override suspend fun getPrimaryRows(): List<BookGroupEntity> =
        rows.values.filter { it.isPrimary }

    override suspend fun getAllForNoteUrl(noteUrl: String): List<BookGroupEntity> =
        rows.values.filter { it.noteUrl == noteUrl }

    override suspend fun deleteSpecific(noteUrl: String, commentKey: String) {
        rows.remove("$commentKey|$noteUrl")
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

/**
 * [DownloadChapterDao] 的内存实现（`download_chapter` 队列表）。
 *
 * 存在的直接理由：换源要顺带删掉旧条目名下的在队任务（见
 * [com.ebook.common.repository.BookRepository.switchSource]），而那条断言问的是
 * 「旧 noteUrl 下还剩几行」——没有这张表就断不了。
 *
 * 语义逐条对齐真 DAO（真 SQL 行为由 `lib_ebook_db` 的 DAO 测试锁，这里换的是「假件代替内存库」
 * 的代价，与 `BookSourceManagerImplTest` 里那份书源假件同一口径）：自增 `id`、
 * `dur_chapter_url` 上的唯一索引（同 URL 冲突即 REPLACE 删旧插新）、按 `note_url` + 章序号取队头/队尾
 * 与取某书全部任务（章序升序）。
 */
class FakeDownloadChapterDao : DownloadChapterDao {
    private val rows = linkedMapOf<Long, DownloadChapterEntity>()
    private var nextId = 1L

    /** 剩余任务数的响应式镜像：每次写表都推一次，与 Room 的失效追踪同构 */
    private val remaining = MutableStateFlow(0)

    override suspend fun getChapterByUrl(chapterUrl: String): DownloadChapterEntity? =
        rows.values.firstOrNull { it.durChapterUrl == chapterUrl }

    override suspend fun getFirstByNoteUrl(noteUrl: String): DownloadChapterEntity? =
        sortedFor(noteUrl).firstOrNull()

    override suspend fun getLastByNoteUrl(noteUrl: String): DownloadChapterEntity? =
        sortedFor(noteUrl).lastOrNull()

    override suspend fun getByNoteUrl(noteUrl: String): List<DownloadChapterEntity> = sortedFor(noteUrl)

    override suspend fun getAllTasks(): List<DownloadChapterEntity> =
        rows.values.sortedWith(compareBy({ it.noteUrl }, { it.durChapterIndex }))

    override suspend fun deleteByNoteUrl(noteUrl: String) {
        rows.entries.removeAll { it.value.noteUrl == noteUrl }
        publish()
    }

    override suspend fun count(): Int = rows.size

    override fun observeRemainingCount(): Flow<Int> = remaining

    override suspend fun insert(chapter: DownloadChapterEntity) {
        // 唯一索引 REPLACE：同 dur_chapter_url 的旧行先删掉再插新行
        rows.entries.removeAll { it.value.durChapterUrl == chapter.durChapterUrl }
        val id = if (chapter.id == 0L) nextId++ else chapter.id.also { nextId = maxOf(nextId, it + 1) }
        rows[id] = chapter.copy(id = id)
        publish()
    }

    override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = chapters.forEach { insert(it) }

    override suspend fun delete(chapter: DownloadChapterEntity) {
        rows.remove(chapter.id)
        publish()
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
