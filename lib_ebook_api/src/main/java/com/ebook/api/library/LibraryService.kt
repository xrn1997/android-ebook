package com.ebook.api.library

import com.xrn1997.common.dto.RespDTO
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

private const val LIBRARY = "/api/v1/library"

internal interface LibraryService {
    @GET("$LIBRARY/sources")
    suspend fun sources(@Query("after") after: Long): RespDTO<LibraryPage<LibrarySource>>

    @GET("$LIBRARY/sources/{id}")
    suspend fun source(@Path("id") id: Long, @Query("revision") revision: Long?): RespDTO<LibrarySource>

    @DELETE("$LIBRARY/sources/{id}")
    suspend fun deleteSource(
        @Path("id") id: Long,
        @Query("base_revision") baseRevision: Long,
    ): RespDTO<DeleteReceipt>

    @POST("$LIBRARY/sources")
    suspend fun saveSource(@Body source: SaveSource): RespDTO<LibrarySource>

    @GET("$LIBRARY/books")
    suspend fun books(@Query("after") after: Long): RespDTO<LibraryPage<LibraryBook>>

    @GET("$LIBRARY/books/{id}")
    suspend fun book(@Path("id") bookId: Long): RespDTO<LibraryBook>

    @DELETE("$LIBRARY/books/{id}")
    suspend fun deleteBook(@Path("id") bookId: Long): RespDTO<DeleteReceipt>

    @Multipart
    @POST("$LIBRARY/files")
    suspend fun upload(
        @Part file: MultipartBody.Part,
        @Part("title") title: RequestBody,
        @Part("author") author: RequestBody,
        @Part("format") format: RequestBody,
    ): RespDTO<LibraryBook>

    @Streaming
    @GET("$LIBRARY/books/{id}/file")
    suspend fun download(@Path("id") id: Long): ResponseBody

    @POST("$LIBRARY/links")
    suspend fun saveLink(@Body link: SaveLink): RespDTO<LibraryBook>

    @GET("$LIBRARY/books/{id}/position")
    suspend fun position(@Path("id") bookId: Long): RespDTO<PositionReply>

    @PUT("$LIBRARY/books/{id}/position")
    suspend fun savePosition(
        @Path("id") bookId: Long,
        @Body position: SavePosition,
    ): RespDTO<PositionReply>

    @GET("$LIBRARY/books/{id}/grants")
    suspend fun grants(
        @Path("id") bookId: Long,
        @Query("after") after: Long,
    ): RespDTO<LibraryPage<LibraryGrant>>

    @PUT("$LIBRARY/books/{id}/grants/{uid}")
    suspend fun share(
        @Path("id") bookId: Long,
        @Path("uid") userId: Long,
        @Body grant: Grant,
    ): RespDTO<Grant>

    @GET("$LIBRARY/books/{id}/comments")
    suspend fun comments(
        @Path("id") bookId: Long,
        @Query("after") after: Long,
    ): RespDTO<LibraryPage<LibraryComment>>

    @POST("$LIBRARY/books/{id}/comments")
    suspend fun comment(@Path("id") bookId: Long, @Body comment: PostComment): RespDTO<LibraryComment>

    @DELETE("$LIBRARY/books/{id}/comments/{commentId}")
    suspend fun deleteComment(
        @Path("id") bookId: Long,
        @Path("commentId") commentId: Long,
    ): RespDTO<DeleteReceipt>

    @GET("$LIBRARY/opds-keys")
    suspend fun keys(): RespDTO<List<LibraryKey>>

    @POST("$LIBRARY/opds-keys")
    suspend fun issueKey(@Body key: IssueKey): RespDTO<LibraryKey>

    @DELETE("$LIBRARY/opds-keys/{id}")
    suspend fun revokeKey(@Path("id") id: Long): RespDTO<DeleteReceipt>

    @Streaming
    @GET("$LIBRARY/export")
    suspend fun archive(): ResponseBody
}

@Serializable
internal data class LibraryPage<T>(val items: List<T>, @SerialName("next_after") val nextAfter: Long)

@Serializable
internal data class SaveSource(
    val name: String,
    val tag: String,
    val dialect: String,
    @SerialName("rule_json") val ruleJson: String,
    @SerialName("base_revision") val baseRevision: Long,
    @SerialName("base_source_id") val baseSourceId: Long,
)

@Serializable
internal data class SaveLink(
    val title: String,
    val author: String,
    @SerialName("source_tag") val sourceTag: String,
    val url: String,
)

@Serializable
internal data class SavePosition(@SerialName("base_revision") val baseRevision: Long, val locator: JsonObject)

/** 零修订时两个字段必须显式为 null，缺字段仍属于协议错误。 */
@Serializable
internal data class PositionReply(
    @SerialName("book_id") val bookId: Long,
    val revision: Long,
    val locator: JsonObject?,
    @SerialName("updated_at") val updatedAt: String?,
) {
    fun checked(requestedBookId: Long): LibraryPosition? {
        if (bookId != requestedBookId) throw LibraryIntegrityException()
        if (revision == 0L && locator == null && updatedAt == null) return null
        if (revision <= 0L || locator.isNullOrEmpty() || updatedAt == null) throw LibraryIntegrityException()
        try {
            OffsetDateTime.parse(updatedAt)
        } catch (e: DateTimeParseException) {
            throw LibraryIntegrityException(e)
        }
        return LibraryPosition(bookId, revision, locator, updatedAt)
    }
}

@Serializable
internal data class Grant(val enabled: Boolean)

@Serializable
internal data class PostComment(val content: String)

@Serializable
internal data class DeleteReceipt(val deleted: Boolean)

@Serializable
internal data class IssueKey(val name: String)
