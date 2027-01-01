package com.ebook.common.repository

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentPage
import com.ebook.api.testfixture.StubComments
import com.ebook.api.testfixture.apiAdapter
import com.ebook.api.utils.CoroutineAdapter
import com.xrn1997.common.dto.RespDTO
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentRepositoryTest {
    private val keys = listOf("ck1:test#0", "ck1:old#0")

    @Test
    fun `无聚合键时不请求全站评论`() = runTest {
        val comments = CommentRepository(object : StubComments() {}, apiAdapter())
        for (keys in listOf(emptyList(), listOf("", " "))) {
            val result = comments.getComments(keys, page = 1).getOrThrow()
            assertTrue(result.items.isEmpty())
            assertFalse(result.hasMore)
        }
    }

    @Test
    fun `跨来源查询保留页码和身份，整页后即使总数不可靠仍可查到末页`() = runTest {
        val data = object : StubComments() {
            override suspend fun getComments(commentKeys: List<String>, page: Int, pageSize: Int): RespDTO<CommentPage> {
                assertEquals(keys, commentKeys)
                assertEquals(2, pageSize)
                val rows = when (page) {
                    3 -> listOf(Comment(id = 9), Comment(id = 10))
                    4 -> emptyList()
                    else -> error("页码错误")
                }
                return RespDTO("00000", "", CommentPage(rows))
            }
        }
        val comments = CommentRepository(data, apiAdapter())
        val full = comments.getComments(keys, page = 3, pageSize = 2).getOrThrow()
        assertEquals(listOf(9L, 10L), full.items.map { it.id })
        assertTrue(full.hasMore)
        assertFalse(comments.getComments(keys, page = 4, pageSize = 2).getOrThrow().hasMore)
    }

    @Test
    fun `成功空载荷兼容为空页，业务拒绝保留错误码`() = runTest {
        val data = object : StubComments() {
            override suspend fun getComments(commentKeys: List<String>, page: Int, pageSize: Int): RespDTO<CommentPage> =
                if (page == 1) RespDTO(code = "00000") else RespDTO(code = "A0101", error = "参数非法")
        }
        val comments = CommentRepository(data, apiAdapter())
        val empty = comments.getComments(keys, page = 1).getOrThrow()
        assertTrue(empty.items.isEmpty())
        assertFalse(empty.hasMore)
        val failure = comments.getComments(keys, page = 2).exceptionOrNull()
        assertEquals("A0101", (failure as? CoroutineAdapter.ApiException)?.code)
    }
}
