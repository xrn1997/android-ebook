package com.ebook.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.ebook.db.entity.BookSourceEntity
import kotlinx.coroutines.flow.Flow

/**
 * 书源清单以 URL 为主键。批量导入时权重和时间可能相同，所有列表都用 URL 保证顺序稳定。
 */
@Dao
interface BookSourceDao {
    @Query("SELECT * FROM book_source ORDER BY weight ASC, added_at ASC, url ASC")
    fun observeAll(): Flow<List<BookSourceEntity>>

    @Query("SELECT * FROM book_source ORDER BY weight ASC, added_at ASC, url ASC")
    suspend fun getAll(): List<BookSourceEntity>

    /** 已入架的书仍按原 URL 解析，禁用只影响新候选。 */
    @Query("SELECT * FROM book_source WHERE url = :url")
    suspend fun getByUrl(url: String): BookSourceEntity?

    /** 提供聚合搜索和默认源回落的候选，调用方负责跳过无法解析的行。 */
    @Query("SELECT * FROM book_source WHERE enabled = 1 ORDER BY weight ASC, added_at ASC, url ASC")
    suspend fun getEnabled(): List<BookSourceEntity>

    /** 同 URL 替换整行。覆盖导入时需由调用方保留原有的启用状态、权重等设置。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: BookSourceEntity)

    @Query("UPDATE book_source SET enabled = :enabled WHERE url = :url")
    suspend fun setEnabled(url: String, enabled: Boolean)

    @Query("DELETE FROM book_source WHERE url = :url")
    suspend fun deleteByUrl(url: String): Int
}
