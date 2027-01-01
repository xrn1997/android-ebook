package com.ebook.common.repository

import com.ebook.api.entity.CommentPage
import com.ebook.api.service.comment.CommentDataSource
import com.xrn1997.common.dto.RespDTO
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.BookCommentPage
import com.ebook.common.domain.CommentKey
import com.ebook.common.mapper.toApiComment
import com.ebook.common.mapper.toBookComment
import com.ebook.common.mapper.toBookCommentList
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CommentRepository @Inject constructor(
    private val dataSource: CommentDataSource,
    private val coroutineAdapter: CoroutineAdapter
) {

    suspend fun deleteComment(id: Long): Result<Unit> =
        coroutineAdapter.safeApiCall { dataSource.deleteComment(id) }
            .map { }

    suspend fun getUserComments(page: Int = 1): Result<BookCommentPage> =
        queryCommentPage(PAGE_SIZE) { dataSource.getMyComments(page, PAGE_SIZE) }

    suspend fun addComment(comment: BookComment): Result<BookComment> =
        coroutineAdapter.safeApiCall { dataSource.addComment(comment.toApiComment()) }
            .mapCatching { it.data?.toBookComment() ?: error("添加评论失败") }

    /** 服务端把缺省键解释为全站最新评论，因此旧评论缺键时只能在本地返回空页。 */
    suspend fun getComments(
        commentKeys: List<String>,
        page: Int,
        pageSize: Int = PAGE_SIZE,
    ): Result<BookCommentPage> {
        val keys = CommentKey.forQuery(commentKeys.asSequence())
        if (keys.isEmpty()) return Result.success(BookCommentPage())
        return queryCommentPage(pageSize) { dataSource.getComments(keys, page, pageSize) }
    }

    suspend fun migrateMyComments(oldKey: String, newKey: String): Result<Int> =
        coroutineAdapter.safeApiCall { dataSource.migrateMyComments(oldKey, newKey) }
            .mapCatching { resp -> resp.data?.migratedCount ?: throw Exception("迁移评论失败") }

    /**
     * 评论分页查询：映射为领域页型（data 为空时兜底为空页），
     * [requestedPageSize] 是本次请求的页大小，返回条数达到它即视为可能还有下一页。
     */
    private suspend fun queryCommentPage(
        requestedPageSize: Int,
        block: suspend () -> RespDTO<CommentPage>
    ): Result<BookCommentPage> =
        coroutineAdapter.safeApiCall(block)
            .mapCatching { resp ->
                val items = resp.data?.items?.toBookCommentList() ?: emptyList()
                BookCommentPage(items, hasMore = items.size >= requestedPageSize)
            }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
