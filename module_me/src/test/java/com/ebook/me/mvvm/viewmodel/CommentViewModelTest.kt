package com.ebook.me.mvvm.viewmodel

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentPage
import com.ebook.api.testfixture.StubComments
import com.ebook.api.testfixture.apiAdapter
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.ebook.common.repository.CommentRepository
import com.ebook.common.testing.ViewModelRule
import com.xrn1997.common.dto.RespDTO
import com.xrn1997.common.mvi.Overlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CommentViewModelTest {
    @get:Rule val viewModels = ViewModelRule()

    @Test
    fun `我的评论首屏失败可重试，翻页去重按时间排序，退出后清空`() = runTest {
        val user = SignedInUser(8, "甲", "", "")
        val sessions = object : SessionReader { override val currentUser = MutableStateFlow<SignedInUser?>(user) }
        val data = object : StubComments() {
            var fail = true
            override suspend fun getMyComments(page: Int, pageSize: Int): RespDTO<CommentPage> {
                if (fail) {
                    fail = false
                    return RespDTO(code = "50000", error = "暂不可用")
                }
                val rows = when (page) {
                    1 -> List(pageSize) { Comment(id = it + 1L, addTime = "2026-01-01 10:00:00") }
                    2 -> listOf(Comment(id = 1), Comment(id = 8888), Comment(id = 9999, addTime = "2026-01-01 10:00:01"))
                    else -> error("不应跳页")
                }
                return RespDTO("00000", "", CommentPage(rows, 0L, page, pageSize))
            }
        }
        val model = CommentViewModel(CommentRepository(data, apiAdapter(user.session)), sessions)
            .also(viewModels::track)
        model.onPageAttached()
        val failed = model.uiState.first { it.currentUserId != null && !it.refresh.isRefreshing }
        assertEquals(Overlay.None, failed.overlay)
        assertEquals("暂不可用", failed.loadError)
        model.dispatch(MyCommentIntent.Refresh)
        val first = model.uiState.first { it.list.isNotEmpty() }
        assertNull(first.loadError)
        model.dispatch(MyCommentIntent.LoadMore)
        val last = model.uiState.first { !it.refresh.hasMoreData }
        assertEquals(listOf(9999L) + first.list.map { it.id } + 8888L, last.list.map { it.id })
        sessions.currentUser.value = null
        model.uiEffect.first { it == MyCommentEffect.Close }
        assertTrue(model.uiState.value.list.isEmpty())
    }
}
