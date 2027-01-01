package com.ebook.api.library

import android.util.JsonReader
import android.util.JsonToken
import com.ebook.api.entity.SourceFormat
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.toByteString

internal const val ARCHIVE_MANIFEST = "manifest.json"
internal const val ARCHIVE_VERSION = 1

/** 服务端写入出错会留下未封口的流。先用中央目录核对完整性，验证期间不解压到磁盘。 */
internal suspend fun File.writeArchive(write: suspend (File) -> Unit) = replaceVerified { temp ->
    write(temp)
    currentCoroutineContext().ensureActive()
    try {
        ZipFile(temp).use { it.verifyArchive() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: LibraryIntegrityException) {
        throw e
    } catch (e: IOException) {
        throw LibraryIntegrityException(e)
    } catch (e: IllegalStateException) {
        throw LibraryIntegrityException(e)
    } catch (e: IllegalArgumentException) {
        throw LibraryIntegrityException(e)
    }
}

private suspend fun ZipFile.verifyArchive() {
    val manifest = getEntry(ARCHIVE_MANIFEST) ?: throw LibraryIntegrityException()
    val index = ArchiveIndex(this)
    val fields = mutableSetOf<String>()
    val crc = CRC32()
    val input = CheckedInputStream(getInputStream(manifest), crc)
    JsonReader(InputStreamReader(input, Charsets.UTF_8.newDecoder())).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            require(fields.add(field))
            when (field) {
                "version" -> require(reader.peek() == JsonToken.NUMBER && reader.nextInt() == ARCHIVE_VERSION)
                "books", "sources", "positions", "comments" -> {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        currentCoroutineContext().ensureActive()
                        index.accept(field, reader.record())
                    }
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        require(reader.peek() == JsonToken.END_DOCUMENT)
    }
    require(manifest.crc == crc.value)
    require(fields.containsAll(listOf("version", "books", "sources", "positions", "comments")))
    index.finish()
}

/** 导出的 v1 清单保存原始 JSON 字符串，在线读写则传 JSON 对象。 */
@Serializable
internal data class ArchivedPosition(
    @SerialName("book_id") val bookId: Long,
    val revision: Long,
    val locator: String,
    @SerialName("updated_at") val updatedAt: String,
)

private val archiveJson = Json { ignoreUnknownKeys = true }

// v1 清单各行仅含标量，规则和定位均为原始字符串。逐行消费以免把全部历史规则留在内存。
private fun JsonReader.record(): JsonObject {
    val row = mutableMapOf<String, JsonElement>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        require(key !in row)
        row[key] = when (peek()) {
            JsonToken.STRING -> JsonPrimitive(nextString())
            JsonToken.NUMBER -> {
                val raw = nextString()
                raw.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(raw.toDouble())
            }
            JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
            else -> { skipValue(); JsonNull }
        }
    }
    endObject()
    return JsonObject(row)
}

private class ArchiveIndex(private val zip: ZipFile) {
    private val originals = mutableSetOf<String>()
    private val books = mutableSetOf<Long>()
    private class History(val tag: String) {
        val revisions = mutableSetOf<Long>()
    }

    private val sources = mutableMapOf<Long, History>()
    private val links = mutableSetOf<Pair<String, String>>()
    // 共享书只导出本人进度和评论，不能要求其书目出现在清单中。
    private val positions = mutableSetOf<Long>()
    private val comments = mutableSetOf<Long>()

    suspend fun accept(field: String, row: JsonObject) {
        when (field) {
            "books" -> book(archiveJson.decodeFromJsonElement(row))
            "sources" -> source(archiveJson.decodeFromJsonElement(row))
            "positions" -> position(archiveJson.decodeFromJsonElement(row))
            "comments" -> {
                require((row["book_id"]?.jsonPrimitive?.longOrNull ?: 0L) > 0)
                val comment = archiveJson.decodeFromJsonElement<LibraryComment>(row)
                require(comment.id > 0 && comments.add(comment.id) && comment.userId > 0)
                require(comment.content.isNotBlank() && comment.createdAt.isNotBlank())
            }
        }
    }

    fun finish() {
        require(zip.size() == originals.size + 1)
        val tags = mutableSetOf<String>()
        for (history in sources.values) {
            require(tags.add(history.tag))
            // 修订号从 1 起连续递增，导出时可乱序。用最大值与去重后的数量核对，避免按编号分配。
            require(history.revisions.max() == history.revisions.size.toLong())
        }
        require(links.all { (tag, _) -> tag in tags })
    }

    private fun source(source: LibrarySource) {
        require(source.id > 0)
        require(source.tag.isNotBlank() && source.name.isNotBlank())
        source.checkRule(source.id, source.revision)
        val rule = Json.parseToJsonElement(requireNotNull(source.ruleJson)).jsonObject
        val format = SourceFormat.detect(rule.keys)
        require(source.dialect == format.libraryDialect)
        require(rule[if (format == SourceFormat.SCRIPT) "bookSourceUrl" else "url"] == JsonPrimitive(source.tag))
        val history = sources.getOrPut(source.id) { History(source.tag) }
        require(history.tag == source.tag && history.revisions.add(source.revision))
    }

    private fun position(position: ArchivedPosition) = with(position) {
        require(bookId > 0 && positions.add(bookId) && locator.toByteArray().size <= MAX_LOCATOR_BYTES)
        val obj = Json.parseToJsonElement(locator).jsonObject
        require(PositionReply(bookId, revision, obj, updatedAt).checked(bookId) != null)
    }

    private suspend fun book(book: LibraryBook) = with(book) {
        require(id > 0 && books.add(id) && owned && title.isNotBlank())
        if (format == "network") {
            require(sha256.isEmpty() && size == 0L && sourceTag.isNotBlank())
            val link = requireNotNull(url.toHttpUrlOrNull())
            require(link.username.isEmpty() && link.password.isEmpty())
            require(links.add(sourceTag to url))
            return@with
        }
        fileMime(format)
        require(sourceTag.isEmpty() && url.isEmpty() && sha256.length == 64 && size in 1..LIBRARY_MAX_FILE_BYTES)
        val path = "books/$sha256.$format"
        require(originals.add(sha256))
        val file = zip.getEntry(path) ?: throw LibraryIntegrityException()
        require(file.size == size && zip.digest(file) == sha256)
    }
}

private suspend fun ZipFile.digest(entry: ZipEntry): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val crc = CRC32()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var length = 0L
    getInputStream(entry).use { stream ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = stream.read(buffer)
            if (count == -1) break
            length += count
            require(length <= entry.size)
            crc.update(buffer, 0, count)
            hash.update(buffer, 0, count)
        }
    }
    require(length == entry.size && crc.value == entry.crc)
    return hash.digest().toByteString().hex()
}
