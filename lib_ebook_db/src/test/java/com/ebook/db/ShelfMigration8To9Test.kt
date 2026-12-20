package com.ebook.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.ebook.db.di.DatabaseModule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShelfMigration8To9Test {
    @Test
    fun `原有书架行保留章页时间和匹配信息且不伪造原件关联和精确位置`() = runBlocking {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL(
                "CREATE TABLE book_shelf (note_url TEXT NOT NULL PRIMARY KEY, dur_chapter INTEGER NOT NULL, " +
                    "dur_chapter_page INTEGER NOT NULL, final_date INTEGER NOT NULL, tag TEXT NOT NULL, " +
                    "book_format TEXT, text_charset TEXT, match_name TEXT, match_author TEXT)"
            )
            db.execSQL("INSERT INTO book_shelf VALUES ('old', 42, 7, 1234, 'loc_book', 'TXT', 'GBK', '书', '作者')")
            DatabaseModule.MIGRATION_8_9.migrate(db)
            db.prepare(
                "SELECT dur_chapter, dur_chapter_page, final_date, match_name, original_sha256, " +
                    "progress_ref, progress_offset, progress_context FROM book_shelf WHERE note_url = 'old'"
            ).use { row ->
                assertTrue(row.step())
                assertEquals(42L, row.getLong(0))
                assertEquals(7L, row.getLong(1))
                assertEquals(1234L, row.getLong(2))
                assertEquals("书", row.getText(3))
                for (index in 4..7) assertTrue(row.isNull(index))
            }
        }
    }
}
