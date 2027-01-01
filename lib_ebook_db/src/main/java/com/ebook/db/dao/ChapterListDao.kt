package com.ebook.db.dao

import androidx.room3.*
import com.ebook.db.entity.ChapterAddress
import com.ebook.db.entity.ChapterListEntity

/** 目录定位符以书为作用域。排序按文件序号，不依赖行的插入顺序。 */
@Dao
interface ChapterListDao {
    @Query("SELECT * FROM chapter_list WHERE note_url = :bookNoteUrl ORDER BY dur_chapter_index ASC")
    suspend fun getChaptersForBook(bookNoteUrl: String): List<ChapterListEntity>

    @Query("SELECT dur_chapter_index AS chapterIndex, content_ref AS contentRef FROM chapter_list WHERE note_url = :noteUrl")
    suspend fun addresses(noteUrl: String): List<ChapterAddress>

    @Query("SELECT COUNT(*) FROM chapter_list WHERE note_url = :bookNoteUrl")
    suspend fun countForBook(bookNoteUrl: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(chapters: List<ChapterListEntity>)

    @Query("DELETE FROM chapter_list WHERE note_url = :bookNoteUrl")
    suspend fun deleteChaptersForBook(bookNoteUrl: String)
}
