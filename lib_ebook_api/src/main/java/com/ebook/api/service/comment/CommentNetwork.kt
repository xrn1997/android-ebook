package com.ebook.api.service.comment

import com.ebook.api.RetrofitBuilder
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.entity.CommentMigrateRequest
import com.ebook.api.entity.CommentMigrateResponse
import com.xrn1997.common.dto.RespDTO
import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentPage
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CommentNetwork @Inject constructor(
    retrofitBuilder: RetrofitBuilder,
    serverAddressStore: ServerAddressStore,
) : CommentDataSource {
    private val networkApi: CommentService by lazy {
        val baseUrl = serverAddressStore.effective()?.baseUrl
            ?: throw ServerAddressNotConfiguredException()
        retrofitBuilder.getRetrofitObject(baseUrl).create(CommentService::class.java)
    }

    override suspend fun addComment(comment: Comment): RespDTO<Comment> =
        networkApi.addComment(comment)

    override suspend fun deleteComment(id: Long): RespDTO<Unit> =
        networkApi.deleteComment(id)

    override suspend fun getMyComments(page: Int, pageSize: Int): RespDTO<CommentPage> =
        networkApi.getMyComments(page, pageSize)

    override suspend fun getComments(
        commentKeys: List<String>,
        page: Int,
        pageSize: Int
    ): RespDTO<CommentPage> = networkApi.getComments(
        commentKeys.joinToString(","),
        page,
        pageSize
    )

    override suspend fun migrateMyComments(oldKey: String, newKey: String): RespDTO<CommentMigrateResponse> =
        networkApi.migrateMyComments(CommentMigrateRequest(oldKey, newKey))
}
