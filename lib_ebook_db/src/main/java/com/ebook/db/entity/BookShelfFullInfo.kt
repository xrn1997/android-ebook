package com.ebook.db.entity

import androidx.room3.Embedded
import androidx.room3.Relation

/** 只有单本详情和阅读入口需要完整目录。 */
data class BookShelfFullInfo(
    @Embedded val bookShelf: BookShelfEntity,
    @Relation(
        entity = BookInfoEntity::class,
        parentColumns = ["note_url"],
        entityColumns = ["note_url"]
    )
    val info: BookInfoEntity?,
    @Relation(
        entity = ChapterListEntity::class,
        parentColumns = ["note_url"],
        entityColumns = ["note_url"]
    )
    val chapters: List<ChapterListEntity>
)

/** 书库同步只观察元数据，不订阅目录变化。 */
data class BookShelfMetadata(
    @Embedded val bookShelf: BookShelfEntity,
    @Relation(parentColumns = ["note_url"], entityColumns = ["note_url"])
    val info: BookInfoEntity?,
)

data class ShelfStats(val shelfCount: Int, val recentBookName: String?)

/** 列表只显示标题、封面、作者、读至章和总章数。name 为空表示缺失 book_info。 */
data class BookShelfSummary(
    val noteUrl: String,
    val entryId: String,
    val name: String?,
    val author: String?,
    val coverUrl: String?,
    val position: Int,
    val chapterCount: Int,
    val readTo: String?,
)

/** 判重框展示命中项，确认后用 entryId 复核是否仍是原条目。 */
data class ImportMatch(
    val noteUrl: String,
    val title: String,
    val author: String,
    val isLocal: Boolean,
    val entryId: String,
)
