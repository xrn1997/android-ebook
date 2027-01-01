package com.ebook.common.repository

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.domain.ParsedBookMeta
import com.ebook.db.AppDatabase
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ImportMatch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookGroupDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
    ).build()

    @After
    fun close() = db.close()

    @Test
    fun `判重只返回当前主键相同且信息完整的书 并保留显示名和入架身份`() = runTest {
        val group = db.bookGroupDao()
        val key = ParsedBookMeta("《山海》", "佚名").commentKey
        val other = ParsedBookMeta("山海", "甲").commentKey
        suspend fun add(url: String, tag: String, lastRead: Long, name: String, author: String) {
            db.bookShelfDao().insert(BookShelfEntity(
                noteUrl = url, tag = tag, finalDate = lastRead, entryId = "id-$url",
            ))
            db.bookInfoDao().insert(BookInfoEntity(noteUrl = url, tag = tag, name = name, author = author))
            group.insert(BookGroupEntity(ParsedBookMeta(name, author).commentKey, url, isPrimary = true))
        }
        add("local", BookShelfEntity.LOCAL_TAG, 1, "山海", "未知")
        add("remote", "source", 2, "别名", "")
        group.clearPrimary("remote")
        group.insert(BookGroupEntity(key, "remote", isPrimary = true))
        add("different", "source", 3, "山海", "甲")
        group.addSecondary(BookGroupEntity(key, "different"))
        db.bookShelfDao().insert(BookShelfEntity(noteUrl = "orphan"))
        group.insert(BookGroupEntity(key, "orphan", isPrimary = true))

        assertEquals(listOf(
            ImportMatch("remote", "别名", "", false, "id-remote"),
            ImportMatch("local", "山海", "未知", true, "id-local"),
        ), group.findImportMatches(key))
        assertEquals("different", group.findImportMatches(other).single().noteUrl)
    }

    @Test
    fun `吸收关联和拆分只影响目标书的次键`() = runTest {
        val dao = db.bookGroupDao()
        val primary = BookGroupEntity("main", "book", isPrimary = true)
        val other = BookGroupEntity("old", "other", isPrimary = true)
        dao.insert(primary)
        dao.insert(other)
        dao.addSecondary(primary.copy(isPrimary = false))
        dao.addSecondary(BookGroupEntity("old", "book"))
        assertEquals(setOf("main", "old"), dao.getAllForNoteUrl("book").map { it.commentKey }.toSet())

        dao.deleteSpecific("book", "main")
        dao.deleteSpecific("book", "old")
        assertEquals(listOf(primary), dao.getAllForNoteUrl("book"))
        assertEquals(listOf(other), dao.getAllForNoteUrl("other"))
    }
}
