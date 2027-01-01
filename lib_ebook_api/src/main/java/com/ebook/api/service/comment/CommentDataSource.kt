package com.ebook.api.service.comment

import com.xrn1997.common.dto.RespDTO
import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentMigrateResponse
import com.ebook.api.entity.CommentPage

/** 仅查询章节评论无需登录，删除与迁移只作用于本人的评论。 */
interface CommentDataSource {
    suspend fun addComment(comment: Comment): RespDTO<Comment>

    suspend fun deleteComment(id: Long): RespDTO<Unit>

    suspend fun getMyComments(page: Int, pageSize: Int): RespDTO<CommentPage>

    /** 按完整聚合键查询，多个键取并集。 */
    suspend fun getComments(
        commentKeys: List<String>,
        page: Int,
        pageSize: Int
    ): RespDTO<CommentPage>

    suspend fun migrateMyComments(oldKey: String, newKey: String): RespDTO<CommentMigrateResponse>
}
