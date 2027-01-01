package com.ebook.api.service.comment

import com.xrn1997.common.dto.RespDTO
import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentMigrateRequest
import com.ebook.api.entity.CommentMigrateResponse
import com.ebook.api.entity.CommentPage
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface CommentService {
    @POST("/api/comments")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun addComment(
        @Body comment: Comment
    ): RespDTO<Comment>

    @DELETE("/api/comments/{id}")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun deleteComment(
        @Path("id") id: Long
    ): RespDTO<Unit>

    @GET("/api/comments/my")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun getMyComments(
        @Query("page") page: Int,
        @Query("page_size") pageSize: Int
    ): RespDTO<CommentPage>

    @GET("/api/comments")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun getComments(
        @Query("comment_keys") commentKeys: String,
        @Query("page") page: Int,
        @Query("page_size") pageSize: Int
    ): RespDTO<CommentPage>

    @POST("/api/comments/migrate")
    @Headers("Content-Type:application/json;charset=UTF-8")
    suspend fun migrateMyComments(
        @Body request: CommentMigrateRequest
    ): RespDTO<CommentMigrateResponse>
}
