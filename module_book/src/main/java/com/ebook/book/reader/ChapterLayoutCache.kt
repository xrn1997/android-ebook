package com.ebook.book.reader

/** 同一地址的正文可能等长替换。比较文本本身，避免沿用旧行首。 */
internal data class ChapterLayoutKey(
    val contentRef: String,
    val text: String,
    val fontSizeSp: Float,
    val widthPx: Int,
)

/** 阅读器与预取共用少量最近章节，同一章只排版一次。 */
internal class ChapterLayoutCache {
    private val entries = object : LinkedHashMap<ChapterLayoutKey, List<Int>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ChapterLayoutKey, List<Int>>) = size > 5
    }

    @Synchronized
    fun getOrCompute(key: ChapterLayoutKey, compute: () -> List<Int>): List<Int> =
        entries.getOrPut(key, compute)
}
