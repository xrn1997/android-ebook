package com.ebook.api.service.comment

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentPage
import com.ebook.api.entity.LoginRequest
import com.ebook.api.mockAssets
import com.ebook.api.service.user.MockUserNetwork
import com.ebook.api.testfixture.apiAdapter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MockCommentNetworkTest {
    private val assets = mockAssets()
    private val source = MockCommentNetwork(assets)

    private suspend fun user() = requireNotNull(
        MockUserNetwork(assets, apiAdapter()).login(LoginRequest("reader@example.com", "pw")).getOrThrow().user,
    )

    private suspend fun mine() = requireNotNull(source.getMyComments(1, Int.MAX_VALUE).data).items

    private suspend fun chapter(key: String) = requireNotNull(source.getComments(listOf(key), 1, Int.MAX_VALUE).data).items

    @Test
    fun `我的评论与章节中本人所发的记录一致`() = runTest {
        val me = user()
        val mine = mine()
        assertTrue(mine.isNotEmpty())
        assertTrue(mine.all { it.user.id == me.id && !it.commentKey.isNullOrBlank() })
        val keys = mine.mapNotNull { it.commentKey }.distinct()
        val all = requireNotNull(source.getComments(keys, 1, Int.MAX_VALUE).data).items
        assertEquals(all.filter { it.user.id == me.id }.map { it.id }.toSet(), mine.map { it.id }.toSet())
    }

    @Test
    fun `热门章节逐页读取没有重叠或遗漏，越界不回到首页`() = runTest {
        val keys = listOf("ck1:tianqi#0")
        suspend fun page(n: Int): CommentPage = requireNotNull(source.getComments(keys, n, 20).data)
        val first = page(1)
        assertTrue(first.total > 20)
        val rows = (1..((first.total + 19) / 20).toInt()).flatMap { page(it).items }
        assertEquals(first.total, rows.size.toLong())
        assertEquals(rows.size, rows.map { it.id }.distinct().size)
        assertTrue(rows.all { it.commentKey == keys.single() })
        assertTrue(page(Int.MAX_VALUE).items.isEmpty())
    }

    @Test
    fun `先发表再访问两个列表，作者和时间由服务端填充，删除后两处都消失`() = runTest {
        val key = "ck1:new#3"
        val draft = Comment(commentKey = key, content = "这一章")
        val first = requireNotNull(source.addComment(draft).data)
        val next = requireNotNull(source.addComment(draft).data)
        assertNotEquals(first.id, next.id)
        assertEquals(user().id, first.user.id)
        assertTrue(first.addTime.isNotBlank())
        assertEquals(listOf(next, first), chapter(key))
        assertTrue(mine().containsAll(listOf(first, next)))

        assertEquals("00000", source.deleteComment(first.id).code)
        assertEquals("A0304", source.deleteComment(first.id).code)
        assertEquals(listOf(next), chapter(key))
        assertTrue(mine().none { it.id == first.id })
    }

    @Test
    fun `迁移允许空旧键，目标键非空且按 UTF8 字节限长`() = runTest {
        val key = "书".repeat(66) + "ab"
        assertEquals("A0400", source.migrateMyComments("", "").code)
        assertEquals("A0400", source.migrateMyComments("", key + "c").code)
        assertEquals("00000", source.migrateMyComments("", key).code)
    }

    @Test
    fun `普通账号不能删除他人评论，迁移仅移动本人的记录且只计一次`() = runTest {
        val old = "ck1:tianqi#0"
        val new = "ck1:updated#0"
        val me = user()
        source.addComment(Comment(commentKey = old, content = "一起迁移"))
        val (mine, others) = chapter(old).partition { it.user.id == me.id }
        assertTrue(mine.isNotEmpty())
        assertEquals("A0303", source.deleteComment(others.first().id).code)
        assertEquals("A0305", source.migrateMyComments(old, old).code)
        assertEquals(mine.size, source.migrateMyComments(old, new).data?.migratedCount)
        assertEquals(others, chapter(old))
        assertEquals(mine.map { it.id }.toSet(), chapter(new).map { it.id }.toSet())
        assertEquals(0, source.migrateMyComments(old, new).data?.migratedCount)
    }
}
