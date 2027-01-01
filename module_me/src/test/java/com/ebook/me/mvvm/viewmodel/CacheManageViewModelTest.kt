package com.ebook.me.mvvm.viewmodel

import com.ebook.common.store.BookStore
import com.ebook.common.testing.ViewModelRule
import com.ebook.common.util.formatSize
import com.ebook.me.repository.CacheModel
import com.ebook.me.repository.CacheType
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CacheManageViewModelTest {

    @get:Rule val tempFolder = TemporaryFolder()
    @get:Rule(order = 1) val viewModels = ViewModelRule()

    private lateinit var cacheRoot: File
    private lateinit var booksRoot: File

    @Before
    fun setUp() {
        cacheRoot = tempFolder.newFolder("cache")
        booksRoot = tempFolder.newFolder("books")
    }

    private fun File.put(name: String, size: Int): File =
        File(this, name).apply { parentFile?.mkdirs(); writeText("x".repeat(size)) }

    private suspend fun withCache(test: suspend (CacheManageViewModel) -> Unit) {
        val model = CacheManageViewModel(CacheModel(cacheRoot), BookStore(booksRoot))
            .also(viewModels::track)
        model.uiState.first { it.cacheState.booksSizeText.isNotEmpty() }
        test(model)
    }

    @Test
    fun `书籍内容单列呈现且不计入可清理总量`() = runTest {
        File(cacheRoot, "image_cache").put("cover.bin", 1_000)
        File(booksRoot, "book-a").put("c00001.txt", 5_000)
        File(booksRoot, "book-b").put("c00001.txt", 2_000)

        withCache { model ->
            val state = model.uiState.value.cacheState
            assertEquals(formatSize(7_000), state.booksSizeText)
            assertEquals(2, state.bookCount)
            assertEquals(formatSize(1_000), state.totalText)
            assertEquals(1_000L, state.totalBytes)
        }
    }

    @Test
    fun `清空缓存不删除书籍内容`() = runTest {
        File(cacheRoot, "image_cache").put("cover.bin", 1_000)
        val book = File(booksRoot, "book-a").put("c00001.txt", 5_000)
        withCache { model ->
            val before = model.uiState.value.cacheState
            assertTrue(before.totalBytes > 0)
            model.dispatch(CacheManageIntent.ClearAll)
            val after = model.uiState.first { it.cacheState.totalBytes == 0L }.cacheState
            assertEquals(before.booksSizeText, after.booksSizeText)
            assertEquals(5_000L, book.length())
        }
    }

    @Test
    fun `清理图片的连点不会升级成清空所有缓存`() = runTest {
        val avatar = File(cacheRoot, "image_cache").put("cover", 1_000)
        val temporary = cacheRoot.put("draft", 70)
        withCache { model ->
            model.dispatch(CacheManageIntent.ClearCategory(CacheType.IMAGE))
            model.dispatch(CacheManageIntent.ClearAll)
            assertEquals(CacheManageEffect.Cleared(CacheType.IMAGE), model.uiEffect.first())
            assertFalse(avatar.exists())
            assertEquals(70L, temporary.length())
            assertEquals(70L, model.uiState.value.cacheState.totalBytes)
        }
    }
}
