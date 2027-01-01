package com.ebook.db.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index

/** 文件按章序号定位，网络缓存还需核对正文引用。 */
data class ChapterAddress(val chapterIndex: Int, val contentRef: String)

@Entity(
    tableName = "chapter_list",
    primaryKeys = ["note_url", "content_ref"],
    indices = [
        Index(value = ["note_url", "dur_chapter_index"], name = "idx_chapter_list_book_index")
    ]
)
data class ChapterListEntity(
    @ColumnInfo(name = "note_url")
    var noteUrl: String = String(),
    /** 书内持久序号，允许缺号。 */
    @ColumnInfo(name = "dur_chapter_index")
    var durChapterIndex: Int = 0,
    /** 本地章文件的相对路径或网络正文引用，只在本书内唯一。 */
    @ColumnInfo(name = "content_ref")
    var contentRef: String = String(),
    @ColumnInfo(name = "dur_chapter_name")
    var durChapterName: String = String(),
    /** 与书架归属源一致，本地书为 `loc_book`。 */
    @ColumnInfo(name = "tag")
    var tag: String = String(),
)
