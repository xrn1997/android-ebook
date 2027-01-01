package com.ebook.common.repository

import com.ebook.db.entity.ChapterListEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterTocDiffTest {
    private fun chapter(index: Int) = ChapterListEntity(durChapterIndex = index, contentRef = "chapter/$index")

    private fun chapters(count: Int) = List(count, ::chapter)

    @Test
    fun `空目录可从头补全`() {
        val remote = chapters(3)
        assertEquals(TocDiff.UpToDate, ChapterTocDiff.diff(emptyList(), emptyList()))
        assertEquals(TocDiff.Appendable(remote), ChapterTocDiff.diff(emptyList(), remote))
    }

    @Test
    fun `改名不改变章节身份`() {
        val remote = chapters(2).map { it.copy(durChapterName = "新章名") }
        assertEquals(TocDiff.UpToDate, ChapterTocDiff.diff(chapters(2), remote))
    }

    @Test
    fun `按持久序号排序并只追加末章后的内容 保留中间空位`() {
        val local = listOf(chapter(4), chapter(0), chapter(1))
        val remote = chapters(7).reversed()
        assertEquals(TocDiff.Appendable(listOf(chapter(5), chapter(6))), ChapterTocDiff.diff(local, remote))
    }

    @Test
    fun `远端缺少已读目录中的任一章都拒绝追加`() {
        val local = chapters(3)
        for (missing in local) {
            assertEquals(TocDiff.Diverged, ChapterTocDiff.diff(local, chapters(4) - missing))
        }
    }

    @Test
    fun `末章位置不变但前两章对调时禁止追加`() {
        val remote = listOf(1, 0, 2, 3).mapIndexed { index, ref -> chapter(ref).copy(durChapterIndex = index) }
        assertEquals(TocDiff.Diverged, ChapterTocDiff.diff(chapters(3), remote))
    }

    @Test
    fun `远端重复定位符无论属于旧章还是新章都拒绝追加`() {
        for (duplicate in listOf(chapter(2), chapter(3))) {
            val remote = chapters(4) + duplicate.copy(durChapterIndex = 4)
            assertEquals(TocDiff.Diverged, ChapterTocDiff.diff(chapters(3), remote))
        }
    }
}
