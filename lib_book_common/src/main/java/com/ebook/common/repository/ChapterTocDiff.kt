package com.ebook.common.repository

import com.ebook.db.entity.ChapterListEntity

/** 网络目录允许缺章，但本地章节必须按原顺序出现在远端。 */
sealed interface TocDiff {
    data object UpToDate : TocDiff
    data object Diverged : TocDiff

    /** 序号来自远端，仅表示顺序。落库时重新接在本地最大序号之后。 */
    data class Appendable(val tail: List<ChapterListEntity>) : TocDiff
}

internal object ChapterTocDiff {
    fun diff(local: List<ChapterListEntity>, remote: List<ChapterListEntity>): TocDiff {
        val sorted = remote.sortedBy { it.durChapterIndex }
        val positions = HashMap<String, Int>(sorted.size)
        sorted.forEachIndexed { i, chapter ->
            if (positions.put(chapter.contentRef, i) != null) return TocDiff.Diverged
        }
        var previous = -1
        for (chapter in local.sortedBy { it.durChapterIndex }) {
            val at = positions[chapter.contentRef] ?: return TocDiff.Diverged
            if (at <= previous) return TocDiff.Diverged
            previous = at
        }
        val tail = sorted.drop(previous + 1)
        return if (tail.isEmpty()) TocDiff.UpToDate else TocDiff.Appendable(tail)
    }
}
