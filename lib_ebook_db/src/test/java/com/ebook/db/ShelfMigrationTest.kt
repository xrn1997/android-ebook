package com.ebook.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShelfMigrationTest {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun `旧版书架升级保留进度目录和下载任务且允许另一本书使用相同章节地址`() = runBlocking {
        for (version in 1 until AppDatabase.VERSION) {
            root.checkDatabase(version, seed = { seedShelf(version) }) { db ->
                val shelf = checkNotNull(db.bookShelfDao().getBookByUrl("a"))
                val otherShelf = checkNotNull(db.bookShelfDao().getBookByUrl("a2"))
                assertTrue("v$version", shelf.entryId.isNotEmpty())
                assertTrue("v$version", otherShelf.entryId.isNotEmpty())
                assertTrue("v$version 不同书架条目必须有独立 entry_id", shelf.entryId != otherShelf.entryId)
                assertEquals(42 to 9, shelf.durChapter to shelf.durChapterPage)
                assertEquals("旧书", db.bookInfoDao().getBookInfoByUrl("a")?.name)
                if (version < 3) assertEquals(setOf("a", "a2"), db.bookGroupDao().booksNeedingKeyRepair().toSet())
                if (version >= 9) {
                    assertEquals("shared", shelf.progressRef)
                    assertEquals("已校准", shelf.matchName)
                    val keys = db.bookGroupDao().getAllForNoteUrl("a")
                    assertEquals("primary", keys.single { it.isPrimary }.commentKey)
                }
                val chapters = db.chapterListDao()
                val downloads = db.downloadChapterDao()
                chapters.insertAll(listOf(ChapterListEntity(noteUrl = "b", contentRef = "shared")))
                downloads.insert(DownloadChapterEntity(noteUrl = "b", durChapterUrl = "shared"))
                assertEquals("shared", chapters.getChaptersForBook("a").first().contentRef)
                val queued = downloads.getByNoteUrl("a").single()
                assertEquals("v$version 升级只保留仍归属当前目录的任务", 73L, queued.id)
                assertEquals(version >= 2, queued.forceRefresh)
                if (version >= 3) {
                    assertTrue("v$version 本地书不保留下载任务", downloads.getByNoteUrl("loc").isEmpty())
                }
                if (version >= 9) {
                    assertTrue("v$version 章节序号失配的任务应清理", downloads.getByNoteUrl("stale").isEmpty())
                }
                if (version >= 8) assertEquals(listOf("a"), downloads.pausedBooks())
                assertTrue(downloads.getByNoteUrl("b").single().id > queued.id)
                assertEquals(1, chapters.countForBook("b"))
            }
        }
    }

    private fun SQLiteConnection.seedShelf(version: Int) {
        execSQL("INSERT INTO book_shelf(note_url,dur_chapter,dur_chapter_page,final_date,tag) VALUES ('a',42,9,1,'s')")
        execSQL("INSERT INTO book_shelf(note_url,dur_chapter,dur_chapter_page,final_date,tag) VALUES ('a2',1,0,2,'s')")
        execSQL("INSERT INTO book_info VALUES ('旧书','s','a','',1,'','作者','','','')")
        execSQL("INSERT INTO book_info VALUES ('另一本','s','a2','',2,'','作者','','','')")
        execSQL("INSERT INTO chapter_list VALUES ('a',42,'shared','标题','s'${if (version < 4) ",0" else ""})")
        execSQL("INSERT INTO download_chapter VALUES (73,'a',42,'shared','标题','s','书',''${if (version > 1) ",1" else ""})")
        if (version >= 3) {
            execSQL("INSERT INTO book_shelf(note_url,dur_chapter,dur_chapter_page,final_date,tag) VALUES ('loc',0,0,2,'loc_book')")
            execSQL("INSERT INTO book_info VALUES ('本地书','loc_book','loc','',2,'','作者','','','')")
            execSQL("INSERT INTO chapter_list VALUES ('loc',0,'c00000.txt','首章','loc_book'${if (version < 4) ",0" else ""})")
            execSQL("INSERT INTO download_chapter VALUES (76,'loc',0,'c00000.txt','首章','loc_book','本地书','',0)")
        }
        if (version >= 9) {
            execSQL("INSERT INTO book_shelf(note_url,dur_chapter,dur_chapter_page,final_date,tag) VALUES ('stale',0,0,3,'s')")
            execSQL("INSERT INTO book_info VALUES ('失效队列书','s','stale','',3,'','作者','','','')")
            execSQL("INSERT INTO chapter_list VALUES ('stale',1,'stale-ref','第一章','s')")
            execSQL("INSERT INTO download_chapter VALUES (77,'stale',99,'stale-ref','第一章','s','失效队列书','',0)")
            execSQL("INSERT INTO chapter_list VALUES ('a',44,'same','其他','s')")
            execSQL("INSERT INTO download_chapter VALUES (74,'a',44,'same','其他','old','书','',1)")
            execSQL("INSERT INTO download_chapter VALUES (75,'a',3,'missing','失效','s','书','',0)")
            execSQL("UPDATE book_shelf SET progress_ref='shared', match_name='已校准' WHERE note_url='a'")
            execSQL("INSERT INTO book_group VALUES ('primary','a',1)")
        }
        if (version >= 8) {
            execSQL("INSERT INTO paused_book VALUES ('a'),('gone'),('loc')")
            if (version >= 9) execSQL("INSERT INTO paused_book VALUES ('stale')")
        }
    }
}
