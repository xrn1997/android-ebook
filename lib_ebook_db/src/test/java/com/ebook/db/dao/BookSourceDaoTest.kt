package com.ebook.db.dao

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import com.ebook.db.AppDatabase
import com.ebook.db.entity.BookSourceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookSourceDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: BookSourceDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.bookSourceDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `相同 URL 整行替换后只保留新规则及其默认设置`(): Unit = runBlocking {
        val old = BookSourceEntity(
            url = "https://b.test", name = "旧源", ruleJson = "old",
            enabled = false, weight = 3, group = "漫画", format = "script", addedAt = 111L,
        )
        dao.upsert(old)
        assertEquals(old, dao.getByUrl(old.url))

        val replacement = BookSourceEntity(old.url, "新源", "new")
        dao.upsert(replacement)

        val saved = requireNotNull(dao.getByUrl(old.url))
        assertEquals(listOf(replacement), dao.getAll())
        assertTrue(saved.enabled)
        assertEquals(0, saved.weight)
        assertEquals("小说", saved.group)
        assertEquals("native", saved.format)
        assertTrue(saved.addedAt > old.addedAt)
    }

    @Test
    fun `列表和观察流都按权重、导入时间和 URL 排序，启用列表排除禁用源`(): Unit = runBlocking {
        val first = BookSourceEntity("https://b.test", "Z", "{}", addedAt = 100L)
        val tied = first.copy(url = "https://c.test", name = "A")
        val later = first.copy(url = "https://a.test", addedAt = 200L)
        val disabled = first.copy(url = "https://d.test", enabled = false)
        val heavy = first.copy(url = "https://e.test", weight = 1, addedAt = 10L)
        listOf(heavy, tied, later, disabled, first).forEach { dao.upsert(it) }

        val expected = listOf(first, tied, disabled, later, heavy)
        assertEquals(expected, dao.getAll())
        assertEquals(expected, dao.observeAll().first())
        assertEquals(listOf(first, tied, later, heavy), dao.getEnabled())
    }

    @Test
    fun `切换启用状态只影响目标书源且保留未知格式`(): Unit = runBlocking {
        val source = BookSourceEntity("https://a.test", "A", "rule", weight = 4, format = "FutureFormat")
        val other = BookSourceEntity("https://b.test", "B", "{}")
        dao.upsert(source)
        dao.upsert(other)

        dao.setEnabled(source.url, false)
        assertEquals(source.copy(enabled = false), dao.getByUrl(source.url))
        assertEquals(listOf(other), dao.getEnabled())

        dao.setEnabled(source.url, true)
        assertEquals(source, dao.getByUrl(source.url))
    }

    @Test
    fun `按 URL 删除不影响其他书源，重复删除返回零行`(): Unit = runBlocking {
        val removed = BookSourceEntity("https://a.test", "A", "{}", enabled = false)
        val kept = BookSourceEntity("https://b.test", "B", "{}")
        dao.upsert(removed)
        dao.upsert(kept)

        assertEquals(1, dao.deleteByUrl(removed.url))
        assertNull(dao.getByUrl(removed.url))
        assertEquals(0, dao.deleteByUrl(removed.url))
        assertEquals(listOf(kept), dao.getAll())
    }
}
