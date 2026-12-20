package com.ebook.book.sync

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.ebook.api.library.LIBRARY_MAX_FILE_BYTES
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibrarySync
import com.ebook.book.importer.DuplicateResolution
import com.ebook.book.importer.ImportDuplicateState
import com.ebook.book.importer.LocalBookImporter
import com.ebook.book.importer.LocalImportCoordinator
import com.ebook.book.importer.RestoreOutcome
import com.ebook.common.analyze.local.EpubSizeLimitException
import com.ebook.common.domain.FileNameMetadata
import com.ebook.common.domain.ParsedBookMeta
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class UnsupportedDocument : IOException()
internal class InvalidDocumentSize : IOException()

/** 文档提供方和服务端给出的名字只用于显示与本地判重，不能指定路径或覆盖扩展名。 */
internal fun documentName(title: String, format: String): String {
    if (format !in setOf("txt", "epub", "pdf")) throw UnsupportedDocument()
    val base = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim(' ', '.').ifEmpty { "book" }
    // 文件系统通常限制单段 255 字节。按码点截断，给后缀留空间。
    var end = 0
    var bytes = 0
    while (end < base.length) {
        val next = base.offsetByCodePoints(end, 1)
        bytes += base.substring(end, next).toByteArray().size
        if (bytes > 245) break
        end = next
    }
    return base.substring(0, end) + "." + format
}

/** 不信任提供方报告的长度，最多额外读取一个字节，用以识别超限输入。 */
internal suspend fun copyDocument(input: InputStream, output: OutputStream, limit: Long = LIBRARY_MAX_FILE_BYTES) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
        if (count == -1) break
        total += count
        if (total > limit) throw InvalidDocumentSize()
        output.write(buffer, 0, count)
    }
    if (total == 0L) throw InvalidDocumentSize()
}

/** 备份原件不要求手机能排版它。仅在 EPUB 元数据超出本机限额时回退到文件名。 */
internal suspend fun uploadMetadata(original: File, parse: suspend (File) -> ParsedBookMeta): ParsedBookMeta {
    if (original.extension == "pdf") return ParsedBookMeta(original.nameWithoutExtension, "")
    return try {
        parse(original)
    } catch (e: EpubSizeLimitException) {
        val fallback = FileNameMetadata.parse(original.name)
        ParsedBookMeta(fallback.title.ifBlank { original.nameWithoutExtension }, fallback.author.orEmpty())
    }
}

class LibraryFiles @Inject constructor(
    private val application: Application,
    private val api: LibrarySync,
    private val importer: LocalBookImporter,
    private val coordinator: LocalImportCoordinator,
) {
    private val resolver get() = application.contentResolver

    /** 只上传用户选中的原件。本地书架保存的是切章结果，无法还原上传前字节。 */
    suspend fun upload(uri: Uri): LibraryBook = withScratch { dir ->
        if (uri.scheme != "content") throw UnsupportedDocument()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: throw UnsupportedDocument()
        val format = name.substringAfterLast('.', "").lowercase()
        val original = File(dir, documentName(name.substringBeforeLast('.'), format))
        resolver.openInputStream(uri)?.use { input ->
            original.outputStream().use { copyDocument(input, it) }
        } ?: throw IOException()
        val meta = uploadMetadata(original, importer::parseMetadata)
        currentCoroutineContext().ensureActive()
        api.upload(original, meta.title, meta.author, format)
    }

    internal suspend fun restore(
        book: LibraryBook,
        choose: suspend (ImportDuplicateState.Detected) -> DuplicateResolution,
    ): RestoreOutcome = withScratch { dir ->
        if (book.format != "txt" && book.format != "epub") throw UnsupportedDocument()
        val title = if (book.author.isBlank()) book.title else "《" + book.title + "》 作者：" + book.author
        val original = File(dir, documentName(title, book.format))
        api.download(book, original)
        currentCoroutineContext().ensureActive()
        coordinator.restore(original, book.sha256, choose)
    }

    internal suspend fun verifyOriginal(book: LibraryBook): Boolean = withScratch { dir ->
        if (book.format !in setOf("txt", "epub")) throw UnsupportedDocument()
        val original = File(dir, documentName(book.title, book.format))
        api.download(book, original)
        currentCoroutineContext().ensureActive()
        importer.verifyOriginal(original, book.sha256)
    }

    suspend fun save(book: LibraryBook, destination: Uri) = withScratch { dir ->
        if (destination.scheme != "content") throw UnsupportedDocument()
        val original = File(dir, documentName(book.title, book.format))
        api.download(book, original)
        currentCoroutineContext().ensureActive()
        // 仅在下载并校验完毕后才打开用户选定的输出流。
        resolver.openOutputStream(destination, "wt")?.use { output ->
            original.inputStream().use { copyDocument(it, output) }
        } ?: throw IOException()
    }

    private suspend fun <T> withScratch(block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        val dir = File(application.cacheDir, "library-" + UUID.randomUUID())
        if (!dir.mkdir()) throw IOException()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }
}
