package com.ebook.book.download

import com.ebook.db.entity.ChapterListEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSelectionPlanTest {

    private fun chapter(index: Int) = ChapterListEntity(
        noteUrl = "chapter-book",
        durChapterIndex = index,
        contentRef = "c$index",
        durChapterName = "第${index + 1}章",
        tag = "chapter-src",
    )

    private fun selection(
        chapters: List<ChapterListEntity>,
        cached: Set<Int> = emptySet(),
        queued: Set<Int> = emptySet(),
        paused: Boolean = false,
        focus: Int = -1,
    ) = BookChapterSelection(
        book = DownloadBook("book", "src", "entry"),
        bookName = "书",
        coverUrl = "cover",
        chapters = chapters,
        cachedIndices = cached,
        queuedIndices = queued,
        activeChapterIndex = null,
        initialSelected = emptySet(),
        focusChapter = focus,
        paused = paused,
    )

    @Test
    fun `排队优先于缓存 暂停和迟到的进度不会误标下载中`() {
        val sheet = selection(listOf(0, 2, 3, 6).map(::chapter), cached = setOf(0, 2, 3), queued = setOf(2, 3))
            .copy(activeChapterIndex = 3)
        assertEquals(ChapterDownloadStatus.CACHED, sheet.statusAt(0))
        assertEquals(ChapterDownloadStatus.QUEUED, sheet.statusAt(1))
        assertEquals(ChapterDownloadStatus.DOWNLOADING, sheet.statusAt(2))
        assertEquals(ChapterDownloadStatus.QUEUED, sheet.copy(paused = true).statusAt(2))
        assertEquals(ChapterDownloadStatus.NOT_DOWNLOADED, sheet.copy(activeChapterIndex = 6).statusAt(3))
    }

    @Test
    fun `预勾选只在焦点章起的五十章内排除缓存和队列`() {
        val chapters = (0..60).map(::chapter)
        val selected = initialChapterSelection(
            chapters, cachedIndices = setOf(0, 2), queuedIndices = setOf(1), focusChapter = 0,
        )
        assertEquals((3..49).toSet(), selected)
        assertEquals(setOf(60), initialChapterSelection(chapters, emptySet(), emptySet(), focusChapter = 60))
        assertTrue(initialChapterSelection(chapters, emptySet(), emptySet(), focusChapter = -1).isEmpty())
    }

    @Test
    fun `确认计划按序构造任务并统计跳过`() {
        val chapters = (0..3).map(::chapter)
        val plan = ChapterDownloadPlan(
            selection(chapters, cached = setOf(0), queued = setOf(1)),
            selected = setOf(2, 0, 1),
        )

        val tasks = plan.tasks()
        assertEquals(listOf(0, 2), tasks.map { it.durChapterIndex })
        assertEquals(2, plan.effectiveCount)
        assertEquals(1, plan.skippedCount)
        assertEquals(setOf(2, 3), plan.uncachedIndices)
        assertTrue(tasks.all { it.forceRefresh })
        assertEquals("book", tasks.first().noteUrl)
        assertEquals("src", tasks.first().tag)
        assertEquals("c0", tasks.first().durChapterUrl)
    }

    @Test
    fun `稀疏目录按位置勾选 按章节持久序号跳过缓存和队列`() {
        val chapters = listOf(0, 2, 3).map(::chapter)
        val sheet = selection(chapters, cached = setOf(0), queued = setOf(2))
        assertEquals(setOf(2), initialChapterSelection(chapters, sheet.cachedIndices, sheet.queuedIndices, 0))

        val plan = ChapterDownloadPlan(sheet, setOf(1, 2))
        assertEquals(setOf(2), plan.uncachedIndices)
        assertEquals(1, plan.skippedCount)
        assertEquals(3, plan.tasks().single().durChapterIndex)
    }

    @Test
    fun `越界勾选不虚增有效数`() {
        val plan = ChapterDownloadPlan(selection((0..1).map(::chapter)), selected = setOf(0, 9))
        assertEquals(1, plan.effectiveCount)
        assertEquals(listOf(0), plan.tasks().map { it.durChapterIndex })
    }

    @Test
    fun `有队列先暂停，暂停后只勾到已排队章节时继续，勾新章才下载`() {
        val running = selection(listOf(chapter(0), chapter(1)), queued = setOf(0))
        val paused = running.copy(paused = true)
        val stop = ChapterDownloadPlan(running, emptySet())
        assertEquals(BookDownloadAction.Pause, stop.bookAction)
        assertTrue(stop.actionEnabled)
        assertEquals(BookDownloadAction.Pause, ChapterDownloadPlan(running, setOf(1)).bookAction)

        val resume = ChapterDownloadPlan(paused, setOf(0))
        assertEquals(BookDownloadAction.Resume, resume.bookAction)
        assertTrue(resume.actionEnabled)
        assertTrue(resume.tasks().isEmpty())

        val add = ChapterDownloadPlan(paused, setOf(0, 1))
        assertEquals(BookDownloadAction.Download, add.bookAction)
        assertTrue(add.actionEnabled)
        assertEquals(1, add.tasks().single().durChapterIndex)
    }

    @Test
    fun `队列清空后即使仍有暂停标记也不能继续`() {
        val plan = ChapterDownloadPlan(selection(listOf(chapter(0)), paused = true), emptySet())
        assertEquals(BookDownloadAction.Download, plan.bookAction)
        assertFalse(plan.actionEnabled)
    }

    @Test
    fun `只在实际新增超过五百章时要求二次确认`() {
        val sheet = selection((0..501).map(::chapter), queued = setOf(0), paused = true)
        assertFalse(ChapterDownloadPlan(sheet, (0..500).toSet()).needsConfirmation)
        assertTrue(ChapterDownloadPlan(sheet, (0..501).toSet()).needsConfirmation)
    }
}
