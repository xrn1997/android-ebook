package com.ebook.api.library

import com.ebook.api.entity.SourceFormat
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

internal const val MAX_LOCATOR_BYTES = 16 * 1024
const val LIBRARY_MAX_RULE_BYTES = 1024 * 1024
const val LIBRARY_MAX_FILE_BYTES = 128L * 1024 * 1024

/** 书库 v1 的传输值，与本地 book_source.format 分开。 */
val SourceFormat.libraryDialect: String
    get() = when (this) {
        SourceFormat.NATIVE -> "android"
        SourceFormat.SCRIPT -> "legado"
    }

/** 书源清单只含版本与摘要，详情才有用户原样上传的 [ruleJson]。 */
@Serializable
data class LibrarySource(
    val id: Long,
    val name: String,
    val tag: String,
    val dialect: String,
    val revision: Long,
    val sha256: String,
    @SerialName("rule_json") val ruleJson: String? = null,
)

/** 服务端的书籍条目。网络书只携带书源标识与链接，文件书携带原文件大小和摘要。 */
@Serializable
data class LibraryBook(
    val id: Long,
    val title: String,
    val author: String,
    val format: String,
    val sha256: String,
    val size: Long,
    @SerialName("source_tag") val sourceTag: String,
    val url: String,
    val owned: Boolean,
)

/** 当前账号在某一本书上的位置。[locator] 中的客户端扩展字段保持原样。 */
data class LibraryPosition(
    val bookId: Long,
    val revision: Long,
    val locator: JsonObject,
    val updatedAt: String,
)

/** 书主可见的授权读者。授权和撤销只按 [userId] 操作。 */
@Serializable
data class LibraryGrant(
    @SerialName("user_id") val userId: Long,
    val username: String,
)

/** 仅在被授权的服务端书籍内可见，与公开章节评论分开。 */
@Serializable
data class LibraryComment(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    val username: String,
    val content: String,
    @SerialName("created_at") val createdAt: String,
)

/** OPDS 只读凭据。[secret] 只在创建时交给用户一次。 */
@Serializable
data class LibraryKey(
    val id: Long,
    val name: String,
    @SerialName("created_at") val createdAt: String,
    val secret: String? = null,
) {
    override fun toString(): String = "LibraryKey(id=$id, createdAt=$createdAt)"
}

/** 清单返回全部分页结果。修订与网络书上传都要确认远端已有的书源。 */
interface LibrarySourceIndex {
    suspend fun sources(): List<LibrarySource>
}

interface LibraryRevisions : LibrarySourceIndex {
    suspend fun source(id: Long): LibrarySource
    suspend fun sourceRevision(id: Long, revision: Long): LibrarySource

    /** 只删除用户已确认的远端书源版本及其历史。有关联书目时由服务端拒绝。 */
    suspend fun deleteSource(id: Long, baseRevision: Long)

    /** 首次提交两项基线均为 0。更新时按用户已确认的书源 ID 和修订号共同校验。 */
    suspend fun saveSource(
        name: String,
        tag: String,
        dialect: String,
        ruleJson: String,
        baseRevision: Long,
        baseSourceId: Long = 0L,
    ): LibrarySource
}

interface LibraryCatalog : LibrarySourceIndex {
    suspend fun books(): List<LibraryBook>
    suspend fun deleteBook(bookId: Long)
    suspend fun saveLink(title: String, author: String, sourceTag: String, url: String): LibraryBook
}

interface LibraryDocuments {
    suspend fun upload(file: File, title: String, author: String, format: String): LibraryBook

    /** 校验长度及摘要后才替换 [destination]，失败清理本次临时文件。 */
    suspend fun download(book: LibraryBook, destination: File)
}

interface LibraryProgress {
    suspend fun book(bookId: Long): LibraryBook

    /** 有权读取但尚未保存位置时返回 null。撤权或书籍已删除仍抛服务端错误。 */
    suspend fun position(bookId: Long): LibraryPosition?

    /** 新建时传 0，更新时提交用户确认的基线。版本冲突交由调用方处理。 */
    suspend fun savePosition(bookId: Long, baseRevision: Long, locator: JsonObject): LibraryPosition
}

interface LibrarySharing {
    suspend fun grants(bookId: Long): List<LibraryGrant>
    suspend fun share(bookId: Long, userId: Long, enabled: Boolean)
    suspend fun comments(bookId: Long): List<LibraryComment>
    suspend fun comment(bookId: Long, content: String): LibraryComment
    suspend fun deleteComment(bookId: Long, commentId: Long)
}

interface LibraryKeys {
    /** 模拟凭据仅在本地生效，没有可供外部阅读器连接的目录。 */
    val isSimulated: Boolean get() = false

    suspend fun keys(): List<LibraryKey>

    /** 服务端返回了凭据却漏发密码时也保留编号，供用户立即撤销。 */
    suspend fun issueKey(name: String): LibraryKey
    suspend fun revokeKey(id: Long)
}

fun interface LibraryExport {
    /** 导出本账号的独立 ZIP，验证清单与全部原件后才替换 [destination]。 */
    suspend fun archive(destination: File)
}
