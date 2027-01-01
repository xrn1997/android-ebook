package com.ebook.common.domain

/** 判重与最终覆盖使用同一个作品键，缺失作者的显示占位词由 [CommentKey] 处理。 */
data class ParsedBookMeta(val title: String, val author: String) {
    val commentKey = CommentKey.compute(title, author)

    companion object {
        /** 优先使用文件内的书名和作者，缺失的字段分别从文件名补全。 */
        fun fromFile(name: String, title: String? = null, author: String? = null): ParsedBookMeta {
            if (title != null && author != null) return ParsedBookMeta(title, author)
            val parsed = FileNameMetadata.parse(name)
            return ParsedBookMeta(title ?: parsed.title, author ?: parsed.author ?: "侠名")
        }
    }
}
