package com.ebook.db.dao

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import com.ebook.db.AppDatabase
import com.ebook.db.entity.SearchHistoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchHistoryDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: SearchHistoryDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.searchHistoryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedHistory() {
        dao.insert(SearchHistoryEntity(type = 2, content = "斗破苍穹", date = 2L))
        dao.insert(SearchHistoryEntity(type = 2, content = "斗罗大陆", date = 1L))
        dao.insert(SearchHistoryEntity(type = 2, content = "凡人修仙传", date = 4L))
        dao.insert(SearchHistoryEntity(type = 1, content = "斗", date = 3L))
    }

    @Test
    fun `展示当前类型的全部历史并按时间倒序排列`() = runBlocking {
        seedHistory()
        assertEquals(listOf("凡人修仙传", "斗破苍穹", "斗罗大陆"), dao.getByType(2).map { it.content })
    }

    @Test
    fun `清除当前类型的全部历史不影响其他类型`() = runBlocking {
        seedHistory()
        dao.clearByType(2)
        assertEquals(0, dao.getByType(2).size)
        assertEquals(listOf("斗"), dao.getByType(1).map { it.content })
    }

    @Test
    fun `查重要求类型和内容都相同`() = runBlocking {
        seedHistory()
        assertEquals("斗破苍穹", dao.findByTypeAndContent(2, "斗破苍穹")?.content)
        assertNull(dao.findByTypeAndContent(2, "斗"))
    }
}
