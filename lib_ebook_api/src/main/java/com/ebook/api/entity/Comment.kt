package com.ebook.api.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 发评论使用归属键和正文，响应额外提供作者、评论编号和发表时间。 */
@Serializable
data class Comment(
    val id: Long = 0L,
    val user: User = User(),
    @SerialName("comment_key") val commentKey: String? = null,
    @SerialName("chapter_name") val chapterName: String? = null,
    @SerialName("book_name") val bookName: String? = null,
    val content: String? = null,
    @SerialName("add_time") val addTime: String = "",
)
