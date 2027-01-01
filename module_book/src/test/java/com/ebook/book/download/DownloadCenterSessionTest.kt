package com.ebook.book.download

import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
class DownloadCenterSessionTest {

    private fun task(noteUrl: String, index: Int) = DownloadChapterEntity(
        noteUrl = noteUrl,
        durChapterIndex = index,
        durChapterUrl = "$noteUrl/ch/$index",
        durChapterName = "第${index + 1}章",
        tag = "https://source",
        bookName = "书",
    )

    private fun selection(
        queued: Set<Int> = emptySet(),
        paused: Boolean = false,
    ) = BookChapterSelection(
        book = DownloadBook("book", "src", "entry"),
        bookName = "书",
        coverUrl = "cover",
        chapters = (0..3).map {
            ChapterListEntity(
                noteUrl = "book",
                durChapterIndex = it,
                contentRef = "book/ch/$it",
                durChapterName = "第${it + 1}章",
                tag = "src",
            )
        },
        cachedIndices = emptySet(),
        queuedIndices = queued,
        activeChapterIndex = null,
        initialSelected = emptySet(),
        focusChapter = -1,
        paused = paused,
    )

    @Test
    fun `共享章节地址的其他书和重新入队的任务不会显示为正在下载`() {
        val session = DownloadCenterSession()
        val active = task("book", 2).copy(id = 12)
        session.onDownloadState(DownloadState.Progress(active))
        val other = active.copy(noteUrl = "other", id = 13)
        assertNull(session.activeChapter(listOf(active), paused = true))
        assertNull(session.activeChapter(listOf(active.copy(tag = "other"))))
        assertNull(session.activeChapter(listOf(other)))
        assertNull(session.activeChapter(listOf(active.copy(id = 14))))
        assertEquals(active, session.activeChapter(listOf(other, active)))
    }

    @Test
    fun `暂停与完成都清除当前任务`() {
        val session = DownloadCenterSession()
        val tasks = listOf(task("book", 1))
        for (state in listOf(DownloadState.Paused, DownloadState.Finished)) {
            session.onDownloadState(DownloadState.Progress(tasks.single()))
            assertEquals(tasks.single(), session.activeChapter(tasks))
            session.onDownloadState(state)
            assertNull(session.activeChapter(tasks))
        }
    }

    @Test
    fun `乐观写入即时收起暂停并并入排队位置`() {
        val session = DownloadCenterSession()
        val before = selection(queued = setOf(0), paused = true)

        val after = session.optimisticEnqueue(before, queuedIndices = setOf(1, 2))

        assertFalse("确认下载即解除暂停的乐观回显（不等下一次 Progress）", after.paused)
        assertEquals(setOf(0, 1, 2), after.queuedIndices)
    }
}
