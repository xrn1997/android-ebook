package com.ebook.api.library

import android.content.Context
import com.ebook.api.service.user.loginFixture
import com.ebook.api.utils.CoroutineAdapter.ApiException
import com.ebook.api.utils.TestAssetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject

/**
 * mock 与独立调试宿主共用的单账号书库。初始为空，所有清单均随写入变化，无法用静态资产回放。
 * 仅进程内持有索引。文件存放在自己的缓存目录，避免整本读进内存或引用随后会被清理的上传副本。
 */
@Singleton
class MockLibrarySync @Inject constructor(
    @ApplicationContext context: Context,
    private val json: Json,
    assets: TestAssetManager,
) : LibrarySync {
    private val me by lazy { requireNotNull(assets.loginFixture(json)) }
    private val cache by lazy {
        File(context.cacheDir, "mock-library").apply {
            mkdirs()
            // 上一进程的索引已丢弃，旧文件不再有可见条目。
            listFiles()?.forEach { if (it.isFile) it.delete() }
        }
    }
    private val mutex = Mutex()
    private val sources = mutableMapOf<String, LibrarySource>()
    private val revisions = mutableListOf<LibrarySource>()
    private val books = mutableMapOf<Long, LibraryBook>()
    private val positions = mutableMapOf<Long, LibraryPosition>()
    private val keys = mutableMapOf<Long, LibraryKey>()
    private val files = mutableMapOf<Long, File>()
    private val comments = mutableMapOf<Long, MutableList<LibraryComment>>()
    private val grants = mutableMapOf<Long, MutableSet<Long>>()
    private var nextId = 1L

    private suspend fun <T> access(action: suspend () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { action() } }

    private fun missing(): Nothing = throw ApiException("A0404", "书库资源不存在或没有权限")

    private fun checkRevision(baseRevision: Long, current: Long?) {
        if (baseRevision != (current ?: 0L)) throw ApiException("A0409", "版本已变更，请刷新后确认")
    }

    override suspend fun sources(): List<LibrarySource> = access {
        sources.values.map { it.copy(ruleJson = null) }
    }

    override suspend fun source(id: Long): LibrarySource = access {
        sources.values.firstOrNull { it.id == id } ?: missing()
    }

    override suspend fun sourceRevision(id: Long, revision: Long): LibrarySource = access {
        revisions.firstOrNull { it.id == id && it.revision == revision } ?: missing()
    }

    override suspend fun deleteSource(id: Long, baseRevision: Long) = access {
        if (baseRevision <= 0L) throw ApiException("A0400", "删除书源需要有效的修订号")
        val source = sources.values.firstOrNull { it.id == id } ?: missing()
        checkRevision(baseRevision, source.revision)
        if (books.values.any { it.format == "network" && it.sourceTag == source.tag }) {
            throw ApiException("A0412", "书源仍有关联的网络书")
        }
        sources.remove(source.tag)
        revisions.removeAll { it.id == id }
        Unit
    }

    override suspend fun saveSource(
        name: String,
        tag: String,
        dialect: String,
        ruleJson: String,
        baseRevision: Long,
        baseSourceId: Long,
    ): LibrarySource = access {
        require(ruleJson.toByteArray().size <= LIBRARY_MAX_RULE_BYTES)
        val old = sources[tag]
        if (baseRevision < 0 || baseSourceId < 0 || (baseRevision == 0L) != (baseSourceId == 0L)) {
            throw ApiException("A0400", "书源基线不完整")
        }
        if (baseRevision > 0 && old?.id != baseSourceId) throw ApiException("A0409", "书源已变更")
        val hash = ruleJson.ruleDigest()
        if (old != null && old.sha256 == hash && old.name == name && old.dialect == dialect) return@access old
        checkRevision(baseRevision, old?.revision)
        LibrarySource(old?.id ?: nextId++, name, tag, dialect, baseRevision + 1, hash, ruleJson)
            .also {
                sources[tag] = it
                revisions += it
            }
    }

    override suspend fun books(): List<LibraryBook> = access { books.values.toList() }

    override suspend fun book(bookId: Long): LibraryBook = access { books[bookId] ?: missing() }

    override suspend fun deleteBook(bookId: Long) = access {
        if (books[bookId]?.owned != true) missing()
        books.remove(bookId)
        grants.remove(bookId)
        positions.remove(bookId)
        comments.remove(bookId)
        files.remove(bookId)?.delete()
        Unit
    }

    override suspend fun upload(file: File, title: String, author: String, format: String): LibraryBook = access {
        fileMime(format)
        require(file.isFile && file.length() in 1..LIBRARY_MAX_FILE_BYTES)
        val copy = File.createTempFile("book-", ".$format", cache)
        try {
            val hash = file.inputStream().use { it.copyAndHash(copy, LIBRARY_MAX_FILE_BYTES) }
            require(copy.length() in 1..LIBRARY_MAX_FILE_BYTES)
            books.values.firstOrNull { it.sha256 == hash }?.let { return@access it }
            LibraryBook(nextId++, title, author, format, hash, copy.length(), "", "", true).also {
                books[it.id] = it
                files[it.id] = copy
            }
        } finally {
            if (!files.containsValue(copy)) copy.delete()
        }
    }

    override suspend fun download(book: LibraryBook, destination: File) = access {
        val original = files[book.id]?.takeIf { it.isFile } ?: missing()
        book.downloadVerified(destination) { temp ->
            original.inputStream().use { it.copyAndHash(temp, book.size) }
        }
    }

    override suspend fun saveLink(title: String, author: String, sourceTag: String, url: String): LibraryBook = access {
        if (sourceTag !in sources) missing()
        books.values.firstOrNull { it.sourceTag == sourceTag && it.url == url }
            ?: LibraryBook(nextId++, title, author, "network", "", 0L, sourceTag, url, true)
                .also { books[it.id] = it }
    }

    override suspend fun position(bookId: Long): LibraryPosition? = access {
        if (bookId !in books) missing()
        positions[bookId]
    }

    override suspend fun savePosition(bookId: Long, baseRevision: Long, locator: JsonObject): LibraryPosition = access {
        if (bookId !in books) missing()
        if (baseRevision < 0 || locator.isEmpty() || locator.toString().toByteArray().size > 16 * 1024) {
            throw ApiException("A0400", "阅读位置无效")
        }
        checkRevision(baseRevision, positions[bookId]?.revision)
        LibraryPosition(bookId, baseRevision + 1, locator, Instant.now().toString()).also { positions[bookId] = it }
    }

    override suspend fun grants(bookId: Long): List<LibraryGrant> = access {
        if (books[bookId]?.owned != true) missing()
        // 单账号 mock 没有用户目录，按入参生成其他读者的展示名。
        grants[bookId].orEmpty().sorted().map { LibraryGrant(it, "reader_$it") }
    }

    override suspend fun share(bookId: Long, userId: Long, enabled: Boolean) = access {
        if (userId <= 0 || userId == me.id) throw ApiException("A0400", "授权对象无效")
        if (books[bookId]?.owned != true) missing()
        if (enabled) grants.getOrPut(bookId) { mutableSetOf() }.add(userId)
        else grants[bookId]?.remove(userId)
        Unit
    }

    override suspend fun comments(bookId: Long): List<LibraryComment> = access {
        if (bookId !in books) missing()
        comments[bookId].orEmpty().toList()
    }

    override suspend fun comment(bookId: Long, content: String): LibraryComment = access {
        if (bookId !in books) missing()
        LibraryComment(nextId++, me.id, me.username, content, Instant.now().toString()).also {
            comments.getOrPut(bookId) { mutableListOf() }.add(it)
        }
    }

    override suspend fun deleteComment(bookId: Long, commentId: Long) = access {
        if (comments[bookId]?.removeAll { it.id == commentId } != true) missing()
    }

    override suspend fun keys(): List<LibraryKey> = access { keys.values.toList() }

    override suspend fun issueKey(name: String): LibraryKey = access {
        if (name.isBlank() || name.codePointCount(0, name.length) > 100) throw ApiException("A0400", "名称无效")
        val key = LibraryKey(nextId++, name.trim(), Instant.now().toString())
        keys[key.id] = key
        key.copy(secret = UUID.randomUUID().toString())
    }

    override suspend fun revokeKey(id: Long) = access {
        if (keys.remove(id) == null) missing()
    }

    @OptIn(ExperimentalSerializationApi::class)
    override suspend fun archive(destination: File) = access {
        val manifest = MockManifest(
            version = ARCHIVE_VERSION,
            sources = revisions,
            books = books.values.toList(),
            positions = positions.values.map {
                ArchivedPosition(it.bookId, it.revision, it.locator.toString(), it.updatedAt)
            },
            comments = comments.flatMap { (bookId, posts) ->
                posts.map {
                    JsonObject(json.encodeToJsonElement(it).jsonObject + ("book_id" to JsonPrimitive(bookId)))
                }
            },
        )
        destination.writeArchive(json) { temp ->
            ZipOutputStream(temp.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(ARCHIVE_MANIFEST))
                json.encodeToStream(manifest, zip)
                for (book in manifest.books) {
                    if (book.format == "network") continue
                    val original = files[book.id]?.takeIf { it.isFile } ?: missing()
                    zip.putNextEntry(ZipEntry("books/${book.sha256}.${book.format}"))
                    original.inputStream().use { it.copyCancellable(zip) }
                }
            }
        }
    }
}

/** 导出的 v1 清单保存原始 JSON 字符串，在线读写则传 JSON 对象。 */
@Serializable
private data class ArchivedPosition(
    @SerialName("book_id") val bookId: Long,
    val revision: Long,
    val locator: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
private data class MockManifest(
    val version: Int,
    val sources: List<LibrarySource>,
    val books: List<LibraryBook>,
    val comments: List<JsonObject>,
    val positions: List<ArchivedPosition>,
)
