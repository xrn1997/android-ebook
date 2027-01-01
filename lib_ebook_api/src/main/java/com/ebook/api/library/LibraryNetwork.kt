package com.ebook.api.library

import com.ebook.api.RetrofitBuilder
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.service.user.concluding
import com.ebook.api.utils.CoroutineAdapter
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.dto.RespDTO
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody

/** 同步只访问用户已配置的 ebook-server，网络书 URL 仅作元数据，不作为请求地址。 */
@Singleton
class LibraryNetwork @Inject constructor(
    retrofitBuilder: RetrofitBuilder,
    serverAddressStore: ServerAddressStore,
    private val adapter: CoroutineAdapter,
    private val json: Json,
) : LibraryRevisions, LibraryCatalog, LibraryDocuments, LibraryProgress,
    LibrarySharing, LibraryKeys, LibraryExport {
    private val service by lazy {
        val url = serverAddressStore.effective()?.baseUrl ?: throw ServerAddressNotConfiguredException()
        retrofitBuilder.getRetrofitObject(url).create(LibraryService::class.java)
    }

    private suspend fun <T : Any> request(what: String, send: suspend (LibraryService) -> RespDTO<T>): T {
        // 在异常归一化前取生效地址，未配置时保留专用异常且不构造客户端。
        val api = service
        return adapter.concluding(what) { send(api) }.getOrThrow()
    }

    private suspend fun delete(send: suspend (LibraryService) -> RespDTO<DeleteReceipt>) {
        if (!request("删除结果", send).deleted) throw LibraryIntegrityException()
    }

    private suspend fun <T : Any> pages(
        what: String,
        id: (T) -> Long,
        fetch: suspend (LibraryService, Long) -> RespDTO<LibraryPage<T>>,
    ): List<T> = buildList {
        var after = 0L
        while (true) {
            val page = request(what) { fetch(it, after) }
            for (item in page.items) {
                val next = id(item)
                if (next <= after) throw LibraryIntegrityException()
                add(item)
                after = next
            }
            if (page.nextAfter == 0L) break
            if (page.items.isEmpty() || page.nextAfter != after) throw LibraryIntegrityException()
        }
    }

    override suspend fun sources(): List<LibrarySource> = pages("书源清单", LibrarySource::id) { api, after -> api.sources(after) }

    override suspend fun source(id: Long): LibrarySource = loadSource(id, null)

    override suspend fun sourceRevision(id: Long, revision: Long): LibrarySource = loadSource(id, revision)

    private suspend fun loadSource(id: Long, revision: Long?): LibrarySource = withContext(Dispatchers.IO) {
        request("书源") { it.source(id, revision) }.checkRule(id, revision)
    }

    override suspend fun deleteSource(id: Long, baseRevision: Long) =
        delete { it.deleteSource(id, baseRevision) }

    override suspend fun saveSource(
        name: String,
        tag: String,
        dialect: String,
        ruleJson: String,
        baseRevision: Long,
        baseSourceId: Long,
    ): LibrarySource = request("书源版本") {
        require(ruleJson.toByteArray().size <= LIBRARY_MAX_RULE_BYTES)
        it.saveSource(SaveSource(name, tag, dialect, ruleJson, baseRevision, baseSourceId))
    }.also { source ->
        if (source.id <= 0 || source.revision <= 0 || (baseSourceId != 0L && source.id != baseSourceId) ||
            source.tag != tag || source.name != name || source.dialect != dialect || source.ruleJson != ruleJson ||
            source.sha256 != ruleJson.ruleDigest()
        ) throw LibraryIntegrityException()
    }

    override suspend fun books(): List<LibraryBook> = pages("书籍清单", LibraryBook::id) { api, after -> api.books(after) }

    override suspend fun book(bookId: Long): LibraryBook =
        request("书籍详情") { it.book(bookId) }.also {
            if (it.id != bookId || it.id <= 0L) throw LibraryIntegrityException()
        }

    override suspend fun deleteBook(bookId: Long) = delete { it.deleteBook(bookId) }

    override suspend fun upload(file: File, title: String, author: String, format: String): LibraryBook =
        request("上传的书籍") {
            require(file.isFile && file.length() in 1..LIBRARY_MAX_FILE_BYTES)
            val body = file.asRequestBody(fileMime(format).toMediaType())
            val part = MultipartBody.Part.createFormData("file", "book.$format", body)
            it.upload(part, title.toRequestBody(), author.toRequestBody(), format.toRequestBody())
        }

    // 文件和备份端点都是 HTTP 200。JSON 错误照常进入 A0230 刷新与重放，绝不写进文件。
    private suspend fun <T : Any> stream(
        what: String,
        open: suspend (LibraryService) -> ResponseBody,
        consume: suspend (ResponseBody) -> T,
    ): T = request(what) { api ->
        open(api).use { body ->
            if (body.contentType()?.subtype == "json") {
                if (body.source().request(64 * 1024L + 1)) throw IOException("Oversized error envelope")
                val error = json.decodeFromString<RespDTO<JsonElement>>(body.string())
                RespDTO<T>(code = error.code, error = error.error)
            } else {
                RespDTO(code = ErrorCode.SUCCESS.code, data = consume(body))
            }
        }
    }

    override suspend fun download(book: LibraryBook, destination: File) {
        book.downloadVerified(destination) { temp ->
            stream("书籍文件", { it.download(book.id) }) { it.byteStream().copyAndHash(temp, book.size) }
        }
    }

    override suspend fun saveLink(title: String, author: String, sourceTag: String, url: String): LibraryBook =
        request("网络书") { it.saveLink(SaveLink(title, author, sourceTag, url)) }

    override suspend fun position(bookId: Long): LibraryPosition? =
        request("阅读位置") { it.position(bookId) }.checked(bookId)

    override suspend fun savePosition(bookId: Long, baseRevision: Long, locator: JsonObject): LibraryPosition =
        request("保存后的阅读位置") { it.savePosition(bookId, SavePosition(baseRevision, locator)) }
            .checked(bookId)?.takeIf { it.revision == baseRevision + 1 && it.locator == locator }
            ?: throw LibraryIntegrityException()

    override suspend fun grants(bookId: Long): List<LibraryGrant> =
        pages("授权清单", LibraryGrant::userId) { api, after -> api.grants(bookId, after) }

    override suspend fun share(bookId: Long, userId: Long, enabled: Boolean) {
        val result = request("授权结果") { it.share(bookId, userId, Grant(enabled)) }
        if (result.enabled != enabled) throw LibraryIntegrityException()
    }

    override suspend fun comments(bookId: Long): List<LibraryComment> =
        pages("书籍评论", LibraryComment::id) { api, after -> api.comments(bookId, after) }

    override suspend fun comment(bookId: Long, content: String): LibraryComment =
        request("新评论") { it.comment(bookId, PostComment(content)) }

    override suspend fun deleteComment(bookId: Long, commentId: Long) =
        delete { it.deleteComment(bookId, commentId) }

    override suspend fun keys(): List<LibraryKey> {
        val seen = mutableSetOf<Long>()
        return request("OPDS 凭据列表") { it.keys() }.map {
            if (it.id <= 0 || !seen.add(it.id)) throw LibraryIntegrityException()
            it.copy(secret = null)
        }
    }

    override suspend fun issueKey(name: String): LibraryKey =
        request("OPDS 凭据") { it.issueKey(IssueKey(name)) }

    override suspend fun revokeKey(id: Long) = delete { it.revokeKey(id) }

    override suspend fun archive(destination: File) {
        destination.writeArchive { temp ->
            stream("书库备份", { it.archive() }) { body ->
                temp.outputStream().use { body.byteStream().copyCancellable(it) }
            }
        }
    }
}
