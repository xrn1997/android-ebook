package com.ebook.book.download

/** 起止章号都从 1 开始且包含两端，返回目录下标区间。 */
internal fun parseChapterRange(from: String, to: String, total: Int): IntRange? {
    if (total <= 0) return null
    val fromNo = from.trim().toIntOrNull() ?: return null
    val toNo = to.trim().toIntOrNull() ?: return null
    if (fromNo !in 1..toNo || toNo > total) return null
    return (fromNo - 1) until toNo
}

/** 从焦点章起最多 50 章，包含当前章。 */
internal fun defaultChapterWindow(total: Int, focusChapter: Int): IntRange? {
    if (focusChapter !in 0 until total) return null
    return focusChapter until (focusChapter + minOf(50, total - focusChapter))
}

internal fun defaultRangeSelection(total: Int, selected: Set<Int>, focusChapter: Int): IntRange? {
    if (total <= 0) return null
    if (selected.isNotEmpty()) return selected.min()..selected.max()
    return defaultChapterWindow(total, focusChapter) ?: defaultChapterWindow(total, 0)
}

internal fun originalIndexAt(count: Int, descending: Boolean, position: Int): Int =
    if (descending) count - 1 - position else position

internal fun displayPositionOf(count: Int, descending: Boolean, originalIndex: Int): Int =
    if (descending) count - 1 - originalIndex else originalIndex
