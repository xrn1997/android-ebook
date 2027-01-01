package com.ebook.db.dao

import androidx.room3.*
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.db.entity.PausedBookEntity
import kotlinx.coroutines.flow.Flow

/** 按书架顺序选出第一本有任务且未暂停的网络书，再利用书内序号索引取首章。 */
private const val RUNNABLE_BOOK = """
    SELECT s.note_url FROM book_shelf s
    WHERE s.tag != 'loc_book'
      AND NOT EXISTS (SELECT 1 FROM paused_book p WHERE p.note_url = s.note_url)
      AND EXISTS (SELECT 1 FROM download_chapter d WHERE d.note_url = s.note_url)
    ORDER BY s.final_date DESC, s.rowid LIMIT 1
"""

/** 当前目录里的章节及其可复用的排队记录。 */
data class DownloadSlot(
    val url: String,
    val chapterIndex: Int,
    val tag: String,
    val id: Long?,
    val forceRefresh: Boolean?,
)

data class ActiveDownload(@Embedded val task: DownloadChapterEntity, val number: Int)

/** 展示信息取队首。追加靠前的任务时，正在下载的章节可能已不在队首。 */
data class DownloadSummary(
    val entryId: String,
    val noteUrl: String,
    val bookName: String,
    val coverUrl: String,
    val sourceTag: String,
    val remaining: Int,
    val paused: Boolean,
    @Embedded val active: ActiveDownload?,
)

/** 下载任务与按书暂停标记共用一个生命周期。 */
@Dao
interface DownloadChapterDao {
    @Query("""
        SELECT c.content_ref AS url, c.dur_chapter_index AS chapterIndex, s.tag, d.id, d.force_refresh AS forceRefresh
        FROM chapter_list c
        JOIN book_shelf s ON s.note_url = c.note_url
        LEFT JOIN download_chapter d ON d.note_url = c.note_url AND d.dur_chapter_url = c.content_ref
        WHERE s.entry_id = :entryId AND c.note_url = :noteUrl AND c.content_ref IN (:urls) AND s.tag != 'loc_book'
          AND (d.id IS NULL OR (d.dur_chapter_index = c.dur_chapter_index AND d.tag = s.tag))
    """)
    suspend fun slots(noteUrl: String, entryId: String, urls: List<String>): List<DownloadSlot>

    @Query("SELECT * FROM download_chapter WHERE note_url = (" + RUNNABLE_BOOK + ") ORDER BY dur_chapter_index LIMIT 1")
    suspend fun nextTask(): DownloadChapterEntity?

    @Query("""
        SELECT EXISTS(SELECT 1 FROM book_shelf s JOIN download_chapter d ON d.note_url = s.note_url
            WHERE s.note_url = :noteUrl AND s.entry_id = :entryId AND s.tag = :tag AND d.tag = s.tag)
    """)
    suspend fun hasQueue(noteUrl: String, tag: String, entryId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM download_chapter WHERE id = :id AND force_refresh = :forceRefresh)")
    suspend fun isCurrent(id: Long, forceRefresh: Boolean): Boolean

    @Query("SELECT * FROM download_chapter WHERE note_url = :noteUrl ORDER BY dur_chapter_index")
    suspend fun getByNoteUrl(noteUrl: String): List<DownloadChapterEntity>

    @Query("""
        SELECT s.entry_id AS entryId, q.note_url AS noteUrl, head.book_name AS bookName, head.cover_url AS coverUrl,
               head.tag AS sourceTag, q.remaining, p.note_url IS NOT NULL AS paused, active.*,
               CASE WHEN active.id IS NOT NULL THEN (
                   SELECT COUNT(*) + 1 FROM chapter_list c
                   WHERE c.note_url = q.note_url AND c.dur_chapter_index < active.dur_chapter_index
               ) END AS number
        FROM (SELECT note_url, COUNT(*) AS remaining FROM download_chapter GROUP BY note_url) q
        JOIN download_chapter head ON head.id = (
            SELECT id FROM download_chapter WHERE note_url = q.note_url ORDER BY dur_chapter_index LIMIT 1
        )
        JOIN book_shelf s ON s.note_url = q.note_url AND s.tag = head.tag AND s.tag != 'loc_book'
        LEFT JOIN paused_book p ON p.note_url = q.note_url
        LEFT JOIN download_chapter active ON active.id = :activeId AND active.note_url = q.note_url
        WHERE s.entry_id != ''
        ORDER BY q.note_url
    """)
    suspend fun summaries(activeId: Long?): List<DownloadSummary>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun pause(book: PausedBookEntity)

    @Query("DELETE FROM paused_book WHERE note_url = :noteUrl")
    suspend fun resume(noteUrl: String)

    @Query("SELECT note_url FROM paused_book")
    suspend fun pausedBooks(): List<String>

    @Query("DELETE FROM download_chapter WHERE note_url = :noteUrl")
    suspend fun deleteTasks(noteUrl: String)

    @Transaction
    suspend fun deleteByNoteUrl(noteUrl: String) {
        deleteTasks(noteUrl)
        resume(noteUrl)
    }

    @Query("DELETE FROM paused_book WHERE note_url NOT IN (SELECT note_url FROM download_chapter)")
    suspend fun deleteOrphanPauses()

    @Query("DELETE FROM paused_book")
    suspend fun clearPauses()

    @Query("DELETE FROM download_chapter WHERE note_url NOT IN (SELECT note_url FROM book_shelf WHERE tag != 'loc_book')")
    suspend fun deleteOrphans()

    @Query("SELECT COUNT(*) FROM download_chapter")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM download_chapter")
    fun observeRemainingCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(chapter: DownloadChapterEntity)

    /** 先按书和章节地址取回已有 id，见 [slots]。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(chapters: List<DownloadChapterEntity>)

    /** 在途任务若已升级为强刷，旧请求完成不能替它出队。 */
    @Query("DELETE FROM download_chapter WHERE id = :id AND force_refresh = :forceRefresh")
    suspend fun deleteIfCurrent(id: Long, forceRefresh: Boolean): Int

    @Query("DELETE FROM download_chapter")
    suspend fun clearAll()
}
