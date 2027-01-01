package com.ebook.common.repository

import com.ebook.common.analyze.local.ChapterContent
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.ImportMatch
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.ShelfStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow

/** 书架条目与进度。写入和提交后的事件都由同一个 BookRepository 提供（ADR-0055）。 */
interface ShelfRepository {

    /** 书架变化事件（Added/Removed/ProgressUpdated/ChaptersUpdated），提交后才发。 */
    val bookShelfEvents: SharedFlow<BookShelfEvent>

    /** 同一格式和原件摘要只在唯一命中时可用于恢复进度。 */
    suspend fun findOriginalUrl(format: String, sha256: String): String?

    /** 书库同步需要书架字段和元数据，省略目录。 */
    fun observeBookShelf(): Flow<List<BookShelfEntity>>

    fun observeShelfUrls(): Flow<Set<String>>

    fun observeShelfStats(): Flow<ShelfStats>

    /** 列表摘要，缺失元数据的孤立条目在事务内复核并清理。 */
    suspend fun getShelfSummaries(): List<BookShelfSummary>

    suspend fun findImportMatches(commentKey: String): List<ImportMatch>

    /** 根据 URL 获取书架条目（裸行，无 bookInfo/chapterList）。 */
    suspend fun getBookByUrl(noteUrl: String): BookShelfEntity?

    /** 用路由携带的入架身份回查完整地址。 */
    suspend fun findEntryUrl(entryId: String): String?

    /** 按 URL 取「可直接交给阅读器/UI 的完整条目」。 */
    suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity?

    /** 保存阅读进度（只更新已在书架的行，落点钳到库内行数以内）。 */
    suspend fun saveProgress(bookShelf: BookShelfEntity)

    /** 保证在架并返回完整条目。同源重入沿用库内快照，异源必须显式换源。 */
    suspend fun addToShelf(bookShelf: BookShelfEntity): BookShelfEntity

    /** 移除整条书架记录。覆盖导入传入替代书，在同一事务内校验两本书并转移评论关联。 */
    suspend fun removeFromShelf(bookShelf: BookShelfEntity, replacement: ImportReplacement? = null)

    /** 换源返回实际入架的新版本。已在架时替换原条目，试读时只加入新书。 */
    suspend fun switchSource(
        oldShelf: BookShelfEntity,
        newBook: SearchBookEntity,
    ): Result<BookShelfEntity>

    /** 导入判重命中「补章」处置：把新条目多出的尾部章节并入旧条目，新条目退场。 */
    suspend fun mergeTailChapters(source: BookShelfEntity, target: BookShelfEntity): ImportMergeResult
}

/** 地址只用于查找。计数、同步和读取详情之间均可能同址重加，以最终快照核对原条目。 */
suspend fun ShelfRepository.readGrowth(expected: BookShelfEntity): BookShelfEntity? {
    if (expected.entryId.isBlank()) return null
    return getBookWithDetails(expected.noteUrl)?.takeIf {
        it.noteUrl == expected.noteUrl && it.entryId == expected.entryId && it.tag == expected.tag &&
            it.chapterList.size > expected.chapterList.size
    }
}

/**
 * 章节正文读取面：网络书与本地书统一的单章读取与缓存刷新。
 *
 * 唯一消费者是阅读会话的仓库适配器（`RepositoryReaderSessionGateway`）——
 * 阅读器恢复与翻页都经它读正文。
 */
interface ContentReader {

    /** 按持久章序号读正文。省略定位符时优先查该书目录。 */
    suspend fun loadChapter(
        bookShelf: BookShelfEntity,
        index: Int,
        title: String,
        chapterContentRef: String = "",
    ): ChapterContent?

    /** 按持久章序号与定位符强制抓取网络章。成功才替换文件和内存缓存。 */
    suspend fun refreshChapter(bookShelf: BookShelfEntity, index: Int, chapterContentRef: String = "")
}

/**
 * 目录同步面：远端目录的重抓、纯追加落库与库内目录回读。
 *
 * 消费者是详情页（`BookDetailViewModel`）与阅读会话适配器（`RepositoryReaderSessionGateway`）。
 */
interface ChapterTocSync {

    /**
     * 按需重抓目录并追加新章（限频判窗 + 纯追加判定）；`force` 跳过限频（默认 false）。
     */
    suspend fun syncChaptersFromSource(
        bookShelf: BookShelfEntity,
        force: Boolean = false,
    ): ChapterSyncResult

    /** 只交付同一次入架的目录增长，包括限频期间其他入口已追加的章节。 */
    suspend fun syncAndReadGrowth(bookShelf: BookShelfEntity): BookShelfEntity?
}

data class ImportReplacement(val book: BookShelfEntity, val commentKey: String)

/** 校准页打开时的书架条目和评论键。写入时与当前快照比较，防止改到重加或已校准的书。 */
data class BookMatch(
    val noteUrl: String,
    val entryId: String,
    val name: String,
    val author: String,
    val primaryKey: String,
    val associatedKeys: Set<String>,
)

interface CommentKeys {
    /** 在同一事务内读取入架身份、主键和历史关联，避免校准过程中读到两版键。 */
    suspend fun getBookMatch(noteUrl: String): BookMatch

    suspend fun splitBook(expected: BookMatch, key: String): BookMatch

    /** 保存匹配名和作者，返回新主键。旧主键保留在读并集中。 */
    suspend fun updateMatchMeta(expected: BookMatch, name: String, author: String): String
}
