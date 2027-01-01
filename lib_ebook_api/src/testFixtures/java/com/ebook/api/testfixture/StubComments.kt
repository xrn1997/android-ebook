package com.ebook.api.testfixture

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentMigrateResponse
import com.ebook.api.entity.CommentPage
import com.ebook.api.service.comment.CommentDataSource
import com.xrn1997.common.dto.RespDTO

/** 只替换场景需要的端点，意外请求不能返回伪造的成功值。 */
abstract class StubComments : CommentDataSource {
    override suspend fun getComments(commentKeys: List<String>, page: Int, pageSize: Int): RespDTO<CommentPage> =
        error("未预期的评论查询")

    override suspend fun getMyComments(page: Int, pageSize: Int): RespDTO<CommentPage> =
        error("未预期的本人评论查询")

    override suspend fun addComment(comment: Comment): RespDTO<Comment> = error("未预期的评论提交")
    override suspend fun deleteComment(id: Long): RespDTO<Unit> = error("未预期的评论删除")
    override suspend fun migrateMyComments(oldKey: String, newKey: String): RespDTO<CommentMigrateResponse> =
        error("未预期的评论迁移")
}
