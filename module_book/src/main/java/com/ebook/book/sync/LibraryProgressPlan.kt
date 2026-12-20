package com.ebook.book.sync

import com.ebook.api.library.LibraryBook
import com.ebook.book.reader.ReaderResume
import com.ebook.book.reader.ReaderTextAnchor
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.event.DBCode
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private val digestPattern = Regex("[0-9a-f]{64}")

/** 相同书名、作者、评论键甚至相同文件名都不足以认领位置。 */
internal fun LibraryBook.matches(row: BookShelfEntity): Boolean = when (format) {
    "network" -> canOpenLink() && row.tag == sourceTag && row.noteUrl == url
    "txt", "epub" -> row.tag == BookShelfEntity.LOCAL_TAG && row.bookFormat == format.uppercase() &&
        digestPattern.matches(sha256) && row.originalSha256 == this.sha256
    else -> false
}

private fun ChapterListEntity.refDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(contentRef.toByteArray(Charsets.UTF_8)).toHexString()

private fun validTitle(name: String): Boolean = name.isNotBlank() && name.length <= 512 && name.none { it.isISOControl() }

/**
 * chapter_index 是原目录中的展示顺序，只用于对照。local 的 ordinal 是持久化章号，
 * network 按章节 URL 摘要找回。两者均不把旧设备的页号当作新设备的定位依据。
 */
internal data class ChapterPosition(
    val index: Int,
    val name: String,
    val ordinal: Int?,
    val refDigest: String?,
    val anchor: ReaderTextAnchor?,
) {
    fun locator(): JsonObject = buildJsonObject {
        put("kind", "chapter")
        put("version", 1)
        put("chapter_index", index)
        put("chapter_name", name)
        ordinal?.let { put("chapter_ordinal", it) }
        refDigest?.let { put("chapter_ref_sha256", it) }
        anchor?.let {
            put("offset_utf16", it.offset)
            put("context_sha256", it.contextSha256)
        }
    }

    fun resolve(shelf: BookShelfEntity): ProgressTarget? {
        val chapters = shelf.chapterList
        val sameName = chapters.indices.filter { chapters[it].durChapterName == name }
        val exact = sameName.singleOrNull {
            val row = chapters[it]
            when {
                row.tag != shelf.tag || row.noteUrl != shelf.noteUrl -> false
                shelf.tag == BookShelfEntity.LOCAL_TAG -> row.durChapterIndex == ordinal
                else -> row.contentRef.isNotBlank() && row.refDigest() == refDigest
            }
        }
        if (exact != null) return ProgressTarget(exact, anchor, titleOnly = false)
        // 目录有变，只给用户唯一同名章的章首选择。重名或整章消失时不猜。
        val fallback = sameName.singleOrNull() ?: return null
        val chapter = chapters[fallback]
        if (chapter.noteUrl != shelf.noteUrl || chapter.tag != shelf.tag) return null
        return ProgressTarget(fallback, null, titleOnly = true)
    }

    companion object {
        fun local(shelf: BookShelfEntity): ChapterPosition? {
            val chapter = shelf.chapterList.getOrNull(shelf.durChapter) ?: return null
            val file = shelf.tag == BookShelfEntity.LOCAL_TAG
            if (chapter.noteUrl != shelf.noteUrl || chapter.tag != shelf.tag || chapter.contentRef.isBlank() ||
                chapter.durChapterIndex < 0 || !validTitle(chapter.durChapterName)
            ) return null
            val anchor = if (shelf.progressRef == chapter.contentRef) {
                ReaderTextAnchor.parse(shelf.progressOffset, shelf.progressContext)
            } else null
            return ChapterPosition(
                shelf.durChapter, chapter.durChapterName, chapter.durChapterIndex.takeIf { file },
                if (file) null else chapter.refDigest(), anchor,
            )
        }

        /** 无法解释的其他客户端数据留在服务器上，禁用写入，避免丢失扩展字段。 */
        fun parse(book: LibraryBook, json: JsonObject): ChapterPosition? {
            fun number(key: String): Int? = (json[key] as? JsonPrimitive)
                ?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }
            fun string(key: String): String? =
                (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (!book.supportsProgress() || string("kind") != "chapter" || number("version") != 1) return null
            val index = number("chapter_index")?.takeIf { it < Int.MAX_VALUE } ?: return null
            val name = string("chapter_name")?.takeIf(::validTitle) ?: return null
            val ordinal = number("chapter_ordinal")
            val ref = string("chapter_ref_sha256")
            if (book.format == "network") {
                if (ref == null || !digestPattern.matches(ref) || ordinal != null) return null
            } else if (ordinal == null || ref != null) return null
            val anchor = ReaderTextAnchor.parse(number("offset_utf16"), string("context_sha256"))
            val parsed = ChapterPosition(index, name, ordinal, ref, anchor)
            return parsed.takeIf { it.locator() == json }
        }
    }
}

internal data class ProgressTarget(val chapter: Int, val anchor: ReaderTextAnchor?, val titleOnly: Boolean) {
    fun resume(shelf: BookShelfEntity): ReaderResume = ReaderResume(
        shelf.copy(
            durChapter = chapter, durChapterPage = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN,
            progressRef = null, progressOffset = null, progressContext = null,
        ),
        anchor,
    )
}
