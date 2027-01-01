package com.ebook.db

import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShelfMigration8To9Test {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun `保留旧书的章页和匹配信息，未记录的原件与精确位置仍为空`() = runBlocking {
        root.checkDatabase(8, seed = {
            execSQL(
                """
                INSERT INTO book_shelf(note_url,dur_chapter,dur_chapter_page,final_date,tag,book_format,
                                       text_charset,match_name,match_author)
                VALUES ('old',42,7,1234,'loc_book','TXT','GBK','书','作者')
                """.trimIndent()
            )
        }) { db ->
            val shelf = checkNotNull(db.bookShelfDao().getBookByUrl("old"))
            assertEquals(42 to 7, shelf.durChapter to shelf.durChapterPage)
            assertEquals(1234L, shelf.finalDate)
            assertEquals("书" to "作者", shelf.matchName to shelf.matchAuthor)
            assertEquals("GBK", shelf.textCharset)
            assertNull(shelf.originalSha256)
            assertNull(shelf.progressRef)
            assertNull(shelf.progressOffset)
            assertNull(shelf.progressContext)
        }
    }
}
