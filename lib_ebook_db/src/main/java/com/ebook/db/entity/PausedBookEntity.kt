package com.ebook.db.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

/** 按书暂停保留队列。移除条目或取消该书任务时一并清除（ADR-0036）。 */
@Entity(tableName = "paused_book")
data class PausedBookEntity(
    @PrimaryKey @ColumnInfo(name = "note_url") val noteUrl: String,
)
