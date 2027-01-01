package com.ebook.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ImportMatch

/** 写事务负责保证每个来源恰有一个主评论键。 */
@Dao
interface BookGroupDao {

    /** 按 (comment_key, note_url) upsert 一行关联 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: BookGroupEntity)

    /** 删除某条来源的全部关联行：从书架移除书时随之清理 */
    @Query("DELETE FROM book_group WHERE note_url = :noteUrl")
    suspend fun deleteFor(noteUrl: String)

    /** 只按当前主评论键判重。内连接排除缺少书架行或元数据的孤立条目。 */
    @Query("""
        SELECT s.note_url AS noteUrl, i.name AS title, i.author,
            s.tag = '${BookShelfEntity.LOCAL_TAG}' AS isLocal, s.entry_id AS entryId
        FROM book_group g
        JOIN book_shelf s ON s.note_url = g.note_url
        JOIN book_info i ON i.note_url = g.note_url
        WHERE g.comment_key = :commentKey AND g.is_primary = 1
        ORDER BY s.final_date DESC, s.rowid
    """)
    suspend fun findImportMatches(commentKey: String): List<ImportMatch>

    /** 早期书架没有关联表，旧版重复入架又可能留下多个主键。只有次键时无法判定归属。 */
    @Query("""
        SELECT s.note_url FROM book_shelf s LEFT JOIN book_group g ON s.note_url = g.note_url
        GROUP BY s.note_url HAVING COUNT(g.comment_key) = 0 OR SUM(g.is_primary) > 1
    """)
    suspend fun booksNeedingKeyRepair(): List<String>

    /** 取某条来源的全部关联行（含 isPrimary 标记），供修键面板展示 */
    @Query("SELECT * FROM book_group WHERE note_url = :noteUrl")
    suspend fun getAllForNoteUrl(noteUrl: String): List<BookGroupEntity>

    /** 删除某条来源的特定关联行（拆分操作：只删一行，其余不动） */
    @Query("DELETE FROM book_group WHERE note_url = :noteUrl AND comment_key = :commentKey AND is_primary = 0")
    suspend fun deleteSpecific(noteUrl: String, commentKey: String)

    /**
     * 把 noteUrl 下所有行的 is_primary 清零。
     *
     * 与调用方随后插入/提升的新主键行必须在同一个 `withWriteTransaction` 内执行，
     * 否则中途失败会留下「零行 primary」的状态。
     */
    @Query("UPDATE book_group SET is_primary = 0 WHERE note_url = :noteUrl AND is_primary = 1")
    suspend fun clearPrimary(noteUrl: String)

    /** 添加非主键关联行（合并操作：把另一个键加到当前来源的并集里） */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addSecondary(row: BookGroupEntity)
}
