package com.ebook.db.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** 队列保存任务和通知所需的展示信息。启动 Intent 只发信号，服务从库中取任务。 */
@Entity(
    tableName = "download_chapter",
    indices = [
        Index(value = ["note_url", "dur_chapter_index"], name = "idx_download_chapter_book_index"),
        Index(value = ["note_url", "dur_chapter_url"], name = "idx_download_chapter_book_url", unique = true),
    ]
)
data class DownloadChapterEntity(
    /**
     * 自增主键。构造时留 0 表示"请数据库分配"，重投已有任务时须回填查到的旧 id
     * （见 DownloadBatch.addTasks），否则 REPLACE 会删旧插新、换掉行号。
     */
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    var id: Long = 0,
    /** 所属书的书源侧根地址，与 book_shelf / book_info 的 noteUrl 同源，用于按书成组与按书取消 */
    @ColumnInfo(name = "note_url")
    var noteUrl: String = String(),
    /**
     * 当前章节数
     */
    @ColumnInfo(name = "dur_chapter_index")
    var durChapterIndex: Int = 0,
    /**
     * 当前章节对应的文章地址
     */
    @ColumnInfo(name = "dur_chapter_url")
    var durChapterUrl: String = String(),
    /**
     * 当前章节名称
     */
    @ColumnInfo(name = "dur_chapter_name")
    var durChapterName: String = String(),
    /**
     * 书源归属标记（该任务来自哪个书源，见 CONTEXT.md「书源归属标记」）。
     *
     * ADR-0016 落地后本列是**取 parser 的依据**，不再只是记录：`DownloadRunner` 用它构造
     * `BookLocation.sourceUrl`，正文抓取因此按这本书自己的书源解析（删掉该书源后这些任务会按
     * 普通失败重试并出队，见 `SourceResolver.resolveSource` 的 Missing/Broken）。
     */
    @ColumnInfo(name = "tag")
    var tag: String = String(),
    /** 书名（冗余存储，供常驻通知文案与下载管理页分组标题展示；按书分组实际用的是 noteUrl） */
    @ColumnInfo(name = "book_name")
    var bookName: String = String(),
    /**
     * 小说封面
     *
     * 冗余存储：下载管理页每个分组行要显示缩略图，而它只拿得到队列表的任务，不再回查 book_info。
     */
    @ColumnInfo(name = "cover_url")
    var coverUrl: String = String(),
    /**
     * 强制刷新标记：跳过已有缓存，抓取成功才替换。
     *
     * 阅读器下载入口下发的任务统一带上该标记（刷新缓存能力已合并进下载，
     * 勾中已缓存章节即等价重下，见 ReadBookActivity），对未缓存章节则为空操作。
     * v2 新增列，旧行默认 0（命中即跳过的语义不变）。
     *
     * 该列由 DatabaseModule.MIGRATION_1_2 以 ALTER TABLE 追加（不启用破坏性迁移，见 ADR-0003「Schema 演进」）。
     */
    @ColumnInfo(name = "force_refresh")
    var forceRefresh: Boolean = false,
)
