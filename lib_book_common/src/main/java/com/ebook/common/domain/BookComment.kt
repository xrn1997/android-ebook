package com.ebook.common.domain

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

private val timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

data class BookComment(
    val id: Long,
    val userId: Long,
    val username: String,
    val avatar: String,
    val commentKey: String?,
    val chapterName: String?,
    val bookName: String?,
    val content: String?,
    val addTime: String,
) {
    // 服务端给的是当地时间。按秒排序，展示到分钟，不受设备时区影响。
    internal val postedAt = if (addTime.length != 19) null else try {
        LocalDateTime.parse(addTime, timestamp)
    } catch (_: DateTimeParseException) {
        null
    }
    val displayTime = if (postedAt == null) "" else addTime.take(16)
}
