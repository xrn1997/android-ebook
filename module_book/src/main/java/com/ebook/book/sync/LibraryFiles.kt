package com.ebook.book.sync

import android.app.Application
import android.net.Uri
import com.ebook.api.library.LIBRARY_MAX_FILE_BYTES
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryDocuments
import com.ebook.book.importer.DuplicateResolution
import com.ebook.book.importer.ImportDuplicateState
import com.ebook.book.importer.LocalBookImporter
import com.ebook.book.importer.LocalImportCoordinator
import com.ebook.book.importer.RestoreOutcome
import com.ebook.book.importer.UnsupportedDocument
import com.ebook.book.importer.documentName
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

internal class InvalidDocumentSize : IOException()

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
    private val api: LibraryDocuments,
    private val importer: LocalBookImporter,
    private val coordinator: LocalImportCoordinator,
) {
    private val resolver get() = application.contentResolver

    /** 只上传用户选中的原件。本地书架保存的是切章结果，无法还原上传前字节。 */
    suspend fun upload(uri: Uri, ensureSession: suspend () -> Unit): LibraryBook = withScratch { dir ->
        if (uri.scheme != "content") throw UnsupportedDocument()
        val original = File(dir, resolver.documentName(uri))
        resolver.openInputStream(uri)?.use { input ->
            original.outputStream().use { copyDocument(input, it) }
        } ?: throw IOException()
        val meta = uploadMetadata(original, importer::parseMetadata)
        ensureSession()
        api.upload(original, meta.title, meta.author, original.extension)
    }

    internal suspend fun restore(
        book: LibraryBook,
        ensureSession: suspend () -> Unit,
        choose: suspend (ImportDuplicateState.Detected) -> DuplicateResolution,
    ): RestoreOutcome = withScratch { dir ->
        if (book.format != "txt" && book.format != "epub") throw UnsupportedDocument()
        val title = if (book.author.isBlank()) book.title else "《" + book.title + "》 作者：" + book.author
        val original = File(dir, documentName(title, book.format))
        api.download(book, original)
        ensureSession()
        coordinator.restore(original, book.sha256, choose)
    }

    internal suspend fun verifyOriginal(book: LibraryBook, ensureSession: suspend () -> Unit): Boolean = withScratch { dir ->
        if (book.format !in setOf("txt", "epub")) throw UnsupportedDocument()
        val original = File(dir, documentName(book.title, book.format))
        api.download(book, original)
        ensureSession()
        importer.verifyOriginal(original, book.sha256)
    }

    suspend fun save(book: LibraryBook, destination: Uri, ensureSession: suspend () -> Unit) = withScratch { dir ->
        if (destination.scheme != "content") throw UnsupportedDocument()
        val original = File(dir, documentName(book.title, book.format))
        api.download(book, original)
        ensureSession()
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
