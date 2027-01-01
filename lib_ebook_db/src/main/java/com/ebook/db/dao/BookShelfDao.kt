package com.ebook.db.dao

import androidx.room3.*
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.BookShelfMetadata
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.ShelfStats
import kotlinx.coroutines.flow.Flow

/** 同一时间的书按原入架顺序展示，统计、下载与列表共用这个顺序。 */
@Dao
interface BookShelfDao {
    @Query("SELECT s.note_url FROM book_shelf s JOIN book_info i ON i.note_url = s.note_url")
    fun observeUrls(): Flow<List<String>>

    @Transaction
    @Query("SELECT * FROM book_shelf ORDER BY final_date DESC, rowid")
    fun observeMetadata(): Flow<List<BookShelfMetadata>>

    @Query("""
        SELECT COUNT(*) AS shelfCount,
            (SELECT i.name FROM book_shelf s JOIN book_info i ON i.note_url = s.note_url
             ORDER BY s.final_date DESC, s.rowid LIMIT 1) AS recentBookName
        FROM book_shelf s JOIN book_info i ON i.note_url = s.note_url
    """)
    fun observeStats(): Flow<ShelfStats>

    /** 目录连续时可按序号直接取章名。数过前面的行，才知道该序号是否仍等于列表位置。 */
    @Query("""
        SELECT s.note_url AS noteUrl, s.entry_id AS entryId, i.name, i.author, i.cover_url AS coverUrl, s.dur_chapter AS position,
            (SELECT COUNT(*) FROM chapter_list c WHERE c.note_url = s.note_url) AS chapterCount,
            (SELECT c.dur_chapter_name FROM chapter_list c
             WHERE c.note_url = s.note_url AND c.dur_chapter_index = s.dur_chapter
               AND (SELECT COUNT(*) FROM chapter_list p
                    WHERE p.note_url = s.note_url AND p.dur_chapter_index < s.dur_chapter) = s.dur_chapter
            ) AS readTo
        FROM book_shelf s LEFT JOIN book_info i ON i.note_url = s.note_url
        ORDER BY s.final_date DESC, s.rowid
    """)
    suspend fun shelfRows(): List<BookShelfSummary>

    @Query("""
        SELECT dur_chapter_name FROM chapter_list WHERE note_url = :noteUrl
        ORDER BY dur_chapter_index LIMIT 1 OFFSET :position
    """)
    suspend fun titleAt(noteUrl: String, position: Int): String?

    /** 历史序号有洞时仍按进度位置读取，只额外投影一行。 */
    @Transaction
    suspend fun summaries(): List<BookShelfSummary> = shelfRows().map { row ->
        if (row.readTo == null && row.position in 0 until row.chapterCount) {
            row.copy(readTo = titleAt(row.noteUrl, row.position))
        } else row
    }

    /** 单本书的完整信息（书架行 + 书籍元数据 + 章节列表）；不在书架时返回 null */
    @Transaction
    @Query("SELECT * FROM book_shelf WHERE note_url = :noteUrl")
    suspend fun getBookFullInfoByUrl(noteUrl: String): BookShelfFullInfo?

    @Query("SELECT note_url FROM book_shelf")
    suspend fun allUrls(): List<String>

    @Query("SELECT note_url FROM book_shelf WHERE entry_id = :entryId AND entry_id != ''")
    suspend fun findEntryUrl(entryId: String): String?

    /** 最多取两行，调用方只接受唯一匹配的本地原件。 */
    @Query("""
        SELECT note_url FROM book_shelf
        WHERE tag = 'loc_book' AND book_format = :format AND original_sha256 = :sha256
        LIMIT 2
    """)
    suspend fun originalUrls(format: String, sha256: String): List<String>

    /** 按 `note_url` 取单条书架记录（判定某书是否在架、读当前进度），未加书架返回 null */
    @Query("SELECT * FROM book_shelf WHERE note_url = :noteUrl")
    suspend fun getBookByUrl(noteUrl: String): BookShelfEntity?

    /**
     * 写入书架行：主键是自然键 `note_url`，REPLACE 即「按 URL upsert」，存在则整行替换。
     *
     * 只用于「这条书目应当出现在书架上」的写入（加书架/换源/导入）。**保存进度不走这里**：
     * 进度只更新已在架的行（`BookRepository.saveProgress` 先认行、再用 [updateProgress] 写回），
     * 对不存在的 noteUrl 调本方法会造出「有 `book_shelf`、无 `book_info`」的半行。
     *
     * 两点约束：
     * - 只作用于 book_shelf 一张表——实体的 `@Ignore` bookInfo/chapterList 不落库，
     *   book_info / chapter_list / book_group 要分别写，且必须收在同一笔写事务里（见 BookRepository.addToShelf）；
     * - 整行替换意味着未赋值字段会按实体默认值一起写回，调用方必须传完整对象，且会换掉 rowid。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookShelf: BookShelfEntity)

    /** [insert] 的批量版本，同样按 `note_url` upsert、同样只碰 book_shelf 一张表 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(books: List<BookShelfEntity>)

    /** 只写进度，旧阅读快照不能覆盖校准信息。行已移出时返回 0，不重建条目。 */
    @Query(
        "UPDATE book_shelf SET dur_chapter = :chapter, dur_chapter_page = :page, " +
            "progress_ref = :progressRef, progress_offset = :offset, progress_context = :context, " +
            "final_date = :finalDate WHERE note_url = :noteUrl AND entry_id = :entryId"
    )
    suspend fun updateProgress(
        noteUrl: String, entryId: String, chapter: Int, page: Int, finalDate: Long,
        progressRef: String?, offset: Int?, context: String?,
    ): Int

    /** 旧条目验证原件后仅补摘要。校验后若发生补章、删除或重新导入，放弃这次关联。 */
    @Query(
        "UPDATE book_shelf SET original_sha256 = :sha256 WHERE note_url = :noteUrl " +
            "AND entry_id = :entryId AND tag = 'loc_book' AND book_format = :format AND original_sha256 IS NULL " +
            "AND (SELECT COUNT(*) FROM chapter_list WHERE note_url = :noteUrl) = :chapterCount"
    )
    suspend fun bindOriginal(
        noteUrl: String, entryId: String, format: String, chapterCount: Int, sha256: String,
    ): Int

    @Query("UPDATE book_shelf SET match_name = :name, match_author = :author WHERE note_url = :noteUrl")
    suspend fun updateMatchMeta(noteUrl: String, name: String, author: String): Int

    /** 删除传入实体对应的书架行（`@Delete` 按主键匹配，忽略实体上的其他字段值） */
    @Delete
    suspend fun delete(bookShelf: BookShelfEntity)

    /** 无级联删除，ShelfEntryStore 在同一事务里清理条目、下载任务和暂停标记。 */
    @Query("DELETE FROM book_shelf WHERE note_url = :noteUrl")
    suspend fun deleteByUrl(noteUrl: String)
}
