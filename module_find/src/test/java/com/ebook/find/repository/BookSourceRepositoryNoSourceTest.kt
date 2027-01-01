package com.ebook.find.repository

import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.TestSourceResolver
import com.ebook.find.UnexpectedParser
import com.ebook.find.entity.BookType
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookSourceRepositoryNoSourceTest {
    @get:Rule val temp = TemporaryFolder()

    private fun repository(sources: TestSourceResolver = TestSourceResolver()) =
        BookSourceRepository(sources, LibraryDiskCache(temp.newFolder()))

    @Test
    fun `没有启用的书源时分类和书城均为空`() = runTest {
        val repository = repository()
        assertTrue(repository.getKindBook("", "/kind", 1).isEmpty())
        assertTrue(repository.getBookTypeList("").isEmpty())
        val page = repository.getLibraryData("", LibraryLoadPolicy.StaleWhileRevalidate).single()
        assertTrue(page.kindBooks.isNullOrEmpty())
    }

    @Test
    fun `指定的分类源被删除后报告失效地址`() = runTest {
        val url = "https://deleted.example"
        val repository = repository()
        val failure = runCatching { repository.getKindBook(url, "/kind", 1) }.exceptionOrNull()
        assertEquals(url, (failure as BookSourceNotFoundException).sourceUrl)
    }

    @Test
    fun `分类按指定源取条目并保留分页规则`() = runTest {
        val source = "https://books.example"
        val parser = object : BookParser by UnexpectedParser {
            override suspend fun getKindBook(url: String, page: Int) =
                listOf(SearchBookEntity(noteUrl = "$url/$page", tag = source))
        }
        val repository = repository(TestSourceResolver(mapOf(source to parser)) { url ->
            if (url == source) listOf(
                SourceExploreEntry("科幻", "/science"),
                SourceExploreEntry("玄幻", "/fantasy/{{page}}"),
                SourceExploreEntry(" ", "/invalid"),
            ) else emptyList()
        })

        val types = repository.getBookTypeList(source)
        assertEquals(listOf(BookType("科幻", "/science"), BookType("玄幻", "/fantasy/{{page}}")), types)
        val book = repository.getKindBook(source, "/science", 2).single()
        assertEquals("/science/2", book.noteUrl)
        assertEquals(source, book.tag)
    }
}
