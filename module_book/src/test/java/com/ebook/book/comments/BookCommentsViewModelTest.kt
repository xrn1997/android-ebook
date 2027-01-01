package com.ebook.book.comments

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentPage
import com.ebook.api.entity.User
import com.ebook.api.testfixture.StubComments
import com.ebook.api.testfixture.apiAdapter
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.ebook.common.mapper.toBookComment
import com.ebook.common.repository.CommentRepository
import com.ebook.common.testing.ViewModelRule
import com.xrn1997.common.dto.RespDTO
import com.xrn1997.common.mvi.Overlay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BookCommentsViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val data = FakeCommentDataSource()
    private val owner = SignedInUser(7, "甲", "", "")
    private val users = MutableStateFlow<SignedInUser?>(owner)

    private fun withComments(
        primary: String? = KEY,
        keys: List<String> = listOf(KEY),
        test: suspend BookCommentsViewModel.() -> Unit,
    ) = runTest {
        val session = object : SessionReader { override val currentUser = users }
        val model = BookCommentsViewModel(CommentRepository(data, apiAdapter(owner.session)), session)
            .also(viewModels::track)
        val comment = Comment(commentKey = primary).toBookComment()
        model.dispatch(BookCommentsIntent.Init(comment, keys))
        model.test()
    }

    @Test
    fun `多键入口缺少主键时仍可阅读，不接受无归属的草稿`() = withComments(null, listOf(KEY, "ck1:alias#0")) {
        data.request(1).succeed(1)
        uiState.first { it.feed.list.isNotEmpty() }
        dispatch(BookCommentsIntent.EditDraft("无归属"))
        dispatch(BookCommentsIntent.Send)
        viewModels.dispatcher.scheduler.advanceUntilIdle()
        assertNull(uiState.value.draft)
        assertTrue(data.pending.tryReceive().isFailure)
    }

    @Test
    fun `首屏失败重试仍取首页，成功后收起错误层`() = withComments {
        data.request(1).fail()
        val failed = uiState.first { it.feed.loadError != null }
        assertEquals("请求失败", failed.feed.loadError)
        dispatch(BookCommentsIntent.Refresh)
        data.request(1).succeed(1)
        val first = uiState.first { it.feed.list.isNotEmpty() }
        assertNull(first.feed.loadError)
    }

    @Test
    fun `追加失败保留前页并抑制触底，手动重试原页后可到达末尾`() = withComments {
        data.request(1).succeed(1)
        val first = uiState.first { it.feed.list.isNotEmpty() }.feed.list
        dispatch(BookCommentsIntent.LoadMore)
        data.request(2).fail()
        val failed = uiState.first { it.feed.refresh.loadMoreFailed }
        assertEquals(first, failed.feed.list)
        assertTrue(failed.feed.refresh.hasMoreData)
        assertEquals(Overlay.None, failed.overlay)

        dispatch(BookCommentsIntent.LoadMore)
        viewModels.dispatcher.scheduler.advanceUntilIdle()
        assertTrue(uiState.value.feed.refresh.loadMoreFailed)
        dispatch(BookCommentsIntent.RetryLoadMore)
        data.request(2).succeed(100, count = 1)
        val done = uiState.first { !it.feed.refresh.hasMoreData }
        assertFalse(done.feed.refresh.loadMoreFailed)
        assertEquals(first.map { it.id } + 100L, done.feed.list.map { it.id })
    }

    @Test
    fun `触底连发两下只追加一页`() = withComments {
        data.request(1).succeed(1)
        val first = uiState.first { it.feed.list.isNotEmpty() }.feed.list
        dispatch(BookCommentsIntent.LoadMore)
        dispatch(BookCommentsIntent.LoadMore)
        data.request(2).succeed(100)
        val loaded = uiState.first { it.feed.list.size > first.size && !it.feed.refresh.isLoadingMore }
        assertEquals(2 * first.size, loaded.feed.list.size)
        dispatch(BookCommentsIntent.LoadMore)
        data.request(3).succeed(200, count = 0)
        uiState.first { !it.feed.refresh.hasMoreData }
    }

    @Test
    fun `同一账号重新登录后，旧评论页清空且不会提交排队中的删除`() = withComments {
        data.request(1).succeed(1)
        uiState.first { it.feed.list.isNotEmpty() }
        dispatch(BookCommentsIntent.DeleteComment(1))
        users.value = SignedInUser(owner.userId, owner.username, "", "")
        viewModels.dispatcher.scheduler.advanceUntilIdle()
        dispatch(BookCommentsIntent.Refresh)
        viewModels.dispatcher.scheduler.advanceUntilIdle()
        assertTrue(uiState.value.feed.list.isEmpty())
        assertTrue(data.deletes.isEmpty())
    }

    @Test
    fun `空白或超长评论保留草稿不提交，恰好一千个字符可完整发送`() = withComments {
        data.request(1).succeed(1, count = 0)
        val limit = "📚".repeat(1000)
        for (draft in listOf("   ", limit + "字")) {
            dispatch(BookCommentsIntent.EditDraft(draft))
            dispatch(BookCommentsIntent.Send)
            assertEquals(BookCommentsEffect.InvalidComment, uiEffect.first())
            assertEquals(draft, uiState.value.draft)
        }
        dispatch(BookCommentsIntent.EditDraft(limit))
        dispatch(BookCommentsIntent.Send)
        val sent = data.pending.receive()
        assertEquals(limit, sent.comment.content)
        sent.finish(true)
        data.request(1).succeed(1, count = 1)
    }

    @Test
    fun `发送中编辑的下一条草稿应保留，重试成功只清空已发的内容`() = withComments {
        data.request(1).succeed(1, count = 0)
        uiState.first { !it.feed.refresh.isRefreshing }
        dispatch(BookCommentsIntent.EditDraft("第一条"))
        dispatch(BookCommentsIntent.Send)
        val first = data.pending.receive()
        assertEquals("第一条", first.comment.content)
        dispatch(BookCommentsIntent.EditDraft("第二条"))
        first.finish(true)
        data.request(1).succeed(1, count = 1)
        assertEquals("第二条", uiState.value.draft)

        dispatch(BookCommentsIntent.Send)
        data.pending.receive().finish(false)
        uiEffect.first { it is BookCommentsEffect.ReportError }
        assertEquals("第二条", uiState.value.draft)
        dispatch(BookCommentsIntent.Send)
        data.pending.receive().finish(true)
        data.request(1).succeed(1, count = 2)
        assertEquals("", uiState.value.draft)
    }

    @Test
    fun `追加中删除成功后从首页重新分页，迟到的下一页不能混入结果`() = withComments {
        data.request(1).succeed(1)
        uiState.first { it.feed.list.isNotEmpty() }
        dispatch(BookCommentsIntent.LoadMore)
        val next = data.request(2)
        dispatch(BookCommentsIntent.DeleteComment(1))
        assertEquals(BookCommentsEffect.CommentDeleted, uiEffect.first())
        next.succeed(100)
        val reload = data.request(1)
        assertTrue(uiState.value.feed.list.none { it.id == 1L || it.id >= 100 })
        reload.succeed(2, count = 1)
        val state = uiState.first { !it.feed.refresh.hasMoreData }
        assertEquals(listOf(2L), state.feed.list.map { it.id })
    }

    @Test
    fun `删除后丢弃旧首页，补刷失败等待手动重试并从首页开始`() = withComments {
        data.request(1).succeed(1)
        val before = uiState.first { it.feed.list.isNotEmpty() }.feed.list
        dispatch(BookCommentsIntent.Refresh)
        val inFlight = data.request(1)
        dispatch(BookCommentsIntent.DeleteComment(1))
        assertEquals(BookCommentsEffect.CommentDeleted, uiEffect.first())
        inFlight.succeed(1)
        data.request(1).fail()
        uiEffect.first { it is BookCommentsEffect.ReportError }
        val failed = uiState.first { !it.feed.refresh.isRefreshing }.feed
        assertEquals(before.filterNot { it.id == 1L }, failed.list)
        assertTrue(failed.refresh.loadMoreFailed)
        dispatch(BookCommentsIntent.LoadMore)
        viewModels.dispatcher.scheduler.advanceUntilIdle()
        assertTrue(data.hasNoPendingPageRequest())

        dispatch(BookCommentsIntent.RetryLoadMore)
        data.request(1).succeed(2)
        val refreshed = uiState.first { !it.feed.refresh.isRefreshing }
        assertEquals(before.size, refreshed.feed.list.size)
        assertEquals(before.last().id + 1, refreshed.feed.list.last().id)
    }
}

private const val KEY = "ck1:tianqi#0"

private class PageRequest(val page: Int, private val size: Int) {
    val response = CompletableDeferred<RespDTO<CommentPage>>()

    fun succeed(firstId: Long, count: Int = size) {
        val comments = List(count) { Comment(id = firstId + it, user = User(id = 7), commentKey = KEY) }
        val result = CommentPage(items = comments, total = count.toLong(), page = page, pageSize = size)
        response.complete(RespDTO(code = "00000", error = "", data = result))
    }

    fun fail() {
        response.complete(RespDTO(code = "50000", error = "请求失败", data = null))
    }
}

private class FakeCommentDataSource : StubComments() {
    private val requests = Channel<PageRequest>(Channel.UNLIMITED)

    fun hasNoPendingPageRequest(): Boolean = requests.tryReceive().isFailure

    suspend fun request(page: Int): PageRequest = requests.receive().also { assertEquals(page, it.page) }

    override suspend fun getComments(commentKeys: List<String>, page: Int, pageSize: Int): RespDTO<CommentPage> {
        val request = PageRequest(page, pageSize)
        requests.send(request)
        return request.response.await()
    }

    class Submission(val comment: Comment) {
        val response = CompletableDeferred<RespDTO<Comment>>()
        fun finish(ok: Boolean) {
            response.complete(if (ok) RespDTO("00000", "", comment) else RespDTO("50000", "未发出", null))
        }
    }

    val pending = Channel<Submission>(Channel.UNLIMITED)
    override suspend fun addComment(comment: Comment): RespDTO<Comment> {
        val submission = Submission(comment)
        pending.send(submission)
        return submission.response.await()
    }

    val deletes = mutableListOf<Long>()
    override suspend fun deleteComment(id: Long): RespDTO<Unit> {
        deletes += id
        return RespDTO(code = "00000", error = "", data = Unit)
    }
}
