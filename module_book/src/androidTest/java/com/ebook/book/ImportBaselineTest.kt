package com.ebook.book

import android.os.Bundle
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ebook.book.importer.LocalBookImporter
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.dao.ChapterListDao
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 计时包含导入和入架，不含造书、核对和清理。原生堆读数包含 SQLite 分配。 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class ImportBaselineTest {
    @get:Rule val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var importer: LocalBookImporter
    @Inject lateinit var chapters: ChapterListDao
    @Inject lateinit var shelf: ShelfRepository

    @Test
    fun `导入两千章TXT时记录基线并核对切分数量`(): Unit = runBlocking {
        hiltRule.inject()
        val runner = InstrumentationRegistry.getInstrumentation()
        val fixture = File.createTempFile("baseline", ".txt", runner.targetContext.cacheDir)
        try {
            buildFixture(fixture)
            val before = Debug.getNativeHeapAllocatedSize()
            val start = System.nanoTime()
            val result = importer.import(fixture)
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            check(result.added) { "书架已有相同夹具，本次不计入导入基线" }
            try {
                val deltaKb = (Debug.getNativeHeapAllocatedSize() - before) / 1024
                val count = chapters.countForBook(result.bookShelf.noteUrl)
                assertEquals(2000, count)
                runner.addResults(Bundle().apply {
                    putLong("baseline.elapsedMs", elapsedMs)
                    putInt("baseline.chapters", count)
                    putLong("baseline.fileKb", fixture.length() / 1024)
                    putLong("baseline.memDeltaKb", deltaKb)
                })
            } finally {
                shelf.removeFromShelf(result.bookShelf)
            }
        } finally {
            fixture.delete()
        }
    }

    private fun buildFixture(target: File) {
        val paragraph = "这是用于基线测量的正文内容，重复若干次以凑出目标章长。"
        target.bufferedWriter().use { writer ->
            for (i in 1..2000) {
                writer.write("第${i}章 基线测试章节 $i\n")
                repeat(3000 / paragraph.length) {
                    writer.write(paragraph)
                    writer.write("\n")
                }
            }
        }
    }
}
