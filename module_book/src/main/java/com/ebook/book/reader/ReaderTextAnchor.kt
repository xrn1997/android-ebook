package com.ebook.book.reader

import com.ebook.db.entity.BookShelfEntity
import java.security.MessageDigest

/**
 * 基于 ChapterContent.displayText 的章内位置。offset 是 UTF-16 代码单元偏移，
 * 摘要只覆盖从落点向后的短窗口。服务器不会收到正文或设备侧 contentRef。
 */
data class ReaderTextAnchor(val offset: Int, val contextSha256: String) {
    internal fun matches(text: String): Boolean = at(text, offset) == this

    companion object {
        private const val CONTEXT_UNITS = 64
        private val digest = Regex("[0-9a-f]{64}")

        internal fun parse(offset: Int?, sha256: String?): ReaderTextAnchor? =
            if (offset != null && offset >= 0 && sha256 != null && digest.matches(sha256)) {
                ReaderTextAnchor(offset, sha256)
            } else null

        internal fun at(text: String, offset: Int): ReaderTextAnchor? {
            if (offset !in text.indices || text[offset].isLowSurrogate()) return null
            var end = offset + minOf(CONTEXT_UNITS, text.length - offset)
            if (text[end - 1].isHighSurrogate()) end--
            if (end <= offset) return null
            val bytes = text.substring(offset, end).toByteArray(Charsets.UTF_8)
            return ReaderTextAnchor(offset, MessageDigest.getInstance("SHA-256").digest(bytes).toHexString())
        }
    }
}

/** 只作为进程内启动参数传递。用户确认恢复后，仍到实际显示并离开阅读器才落库。 */
internal data class ReaderResume(val shelf: BookShelfEntity, val anchor: ReaderTextAnchor?)
