package com.ebook.book.importer

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.BookSourceFile
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.analyze.local.ChapterSink
import com.ebook.common.analyze.local.SourceReader
import com.ebook.common.analyze.local.TxtSourceReader
import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.store.BookStore
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class ImportedBook(val bookShelf: BookShelfEntity, val added: Boolean)

internal enum class OriginalMatch { ABSENT, VERIFIED, DIFFERENT }

/** 先在私有目录切章，再发布正文并一次提交书架条目（spec §6）。 */
@Singleton
class LocalBookImporter @Inject constructor(
    private val bookStore: BookStore,
    @ImportScratch private val scratchDir: File,
    private val readers: @JvmSuppressWildcards Map<BookFormat, SourceReader>,
    private val bookShelfDao: BookShelfDao,
    private val bookShelfRepository: ShelfRepository,
) {
    suspend fun import(source: File): ImportedBook = withSource(source) { import(it) }

    internal suspend fun import(name: String, open: () -> InputStream): ImportedBook =
        withSource(name, open) { import(it) }

    internal suspend fun import(original: Original): ImportedBook = bookStore.changeLibrary {
        val existing = bookShelfRepository.getBookWithDetails(original.md5)
        if (existing != null) {
            check(verifyOrRepair(original, existing, bindLegacy = false)) { "原件与书架条目不一致" }
            ImportedBook(existing, added = false)
        } else {
            ImportedBook(importNew(original), added = true)
        }
    }

    private suspend fun importNew(original: Original): BookShelfEntity {
        val (file, format, reader, id, sha256) = original
        val input = BookSourceFile(file, reader.probeCharset(file))
        val meta = original.metadata
        val location = BookLocation(id, format, BookShelfEntity.LOCAL_TAG)
        val staging = bookStore.beginImport(id)
        try {
            reader.extractCover(input, staging)
            val chapters = reader.buildChapters(input, sink(staging, id)).toList().map { it.toRow(id) }
            check(chapters.isNotEmpty()) { "未能从 ${file.name} 切出任何章节" }
            val cover = staging.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("cover.") }
            val shelf = BookShelfEntity(
                noteUrl = id,
                tag = BookShelfEntity.LOCAL_TAG,
                finalDate = System.currentTimeMillis(),
                bookFormat = format.name,
                textCharset = input.charset,
                originalSha256 = sha256,
                chapterList = chapters,
                bookInfo = BookInfoEntity(
                    name = meta.title,
                    author = meta.author,
                    coverUrl = cover?.let { File(bookStore.bookDir(location), it.name).absolutePath }.orEmpty(),
                ),
            )
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                bookStore.commitImport(staging, id)
                try {
                    bookShelfRepository.addToShelf(shelf)
                } catch (failure: Throwable) {
                    if (bookShelfDao.getBookByUrl(id) == null) bookStore.deleteBook(location)
                    throw failure
                }
            }
        } finally {
            bookStore.abortImport(staging)
        }
    }

    /** 上传书库只取元数据，无需切章入架。 */
    suspend fun parseMetadata(source: File): ParsedBookMeta = withContext(Dispatchers.IO) {
        readerFor(source).second.readMetadata(source)
    }

    private fun readerFor(source: File): Pair<BookFormat, SourceReader> {
        val format = BookFormat.fromExtension(source.extension)
            ?: throw IllegalArgumentException("不支持的本地书格式：${source.extension}")
        val reader = readers[format]
            ?: throw IllegalStateException("没有 $format 的解析器，可用格式：${readers.keys}")
        return format to reader
    }

    private fun sink(staging: File, bookId: String) = object : ChapterSink {
        override suspend fun write(index: Int, paragraphs: List<String>): String {
            bookStore.writeChapterRaw(staging, index, paragraphs.joinToString("\n"))
            return bookStore.chapterRef(bookId, index)
        }
    }

    private fun ChapterEntry.toRow(noteUrl: String) = ChapterListEntity(
        noteUrl = noteUrl,
        durChapterIndex = index,
        contentRef = contentRef,
        durChapterName = title,
        tag = BookShelfEntity.LOCAL_TAG,
    )

    /** 逐章核对目录和已有正文，只有已绑定原件的条目才可补回缺章。 */
    internal suspend fun verifyOriginal(source: File, expectedSha256: String): Boolean =
        withSource(source) { existingOriginal(it, expectedSha256) == OriginalMatch.VERIFIED }

    internal suspend fun existingOriginal(original: Original, expectedSha256: String): OriginalMatch {
        if (original.sha256 != expectedSha256) return OriginalMatch.DIFFERENT
        return bookStore.changeLibrary {
            val shelf = bookShelfRepository.getBookWithDetails(original.md5) ?: return@changeLibrary OriginalMatch.ABSENT
            if (verifyOrRepair(original, shelf, bindLegacy = true)) OriginalMatch.VERIFIED else OriginalMatch.DIFFERENT
        }
    }

    private suspend fun verifyOrRepair(original: Original, shelf: BookShelfEntity, bindLegacy: Boolean): Boolean {
        val (file, format, reader, id, sha256) = original
        val bound = shelf.originalSha256 != null
        if (shelf.tag != BookShelfEntity.LOCAL_TAG || shelf.bookFormat != format.name ||
            shelf.bookInfo == null || shelf.chapterList.isEmpty() || bound && shelf.originalSha256 != sha256
        ) return false
        val location = BookLocation(id, format, shelf.tag)
        val missing = shelf.chapterList.filterNot {
            val stored = bookStore.chapterFile(location, it.durChapterIndex, it.contentRef)
            stored.isFile && stored.canRead()
        }.mapTo(linkedSetOf()) { it.durChapterIndex }
        if (missing.isEmpty() && !bindLegacy) return true
        if (!bound && missing.isNotEmpty()) return false

        val chapters = shelf.chapterList.associateBy { it.durChapterIndex }
        if (chapters.size != shelf.chapterList.size) return false
        val staging = bookStore.beginImport(id)
        try {
            val input = BookSourceFile(file, shelf.textCharset ?: reader.probeCharset(file))
            val validator = object : ChapterSink {
                private var matched = true

                override suspend fun write(index: Int, paragraphs: List<String>): String {
                    val ref = chapters[index]?.contentRef.orEmpty()
                    val text = paragraphs.joinToString("\n")
                    if (!bookStore.matchesChapterRef(id, index, ref)) {
                        matched = false
                    } else if (index in missing) {
                        bookStore.writeChapterRaw(staging, index, text)
                    } else if (bookStore.requireChapter(location, index, ref) != text) {
                        matched = false
                    }
                    return ref
                }

                suspend fun matches(source: Flow<ChapterEntry>): Boolean {
                    matched = true
                    val parsed = source.toList().map { it.toRow(id) }
                    return matched && parsed == shelf.chapterList
                }
            }
            if (!validator.matches(reader.buildChapters(input, validator))) {
                if (reader !is TxtSourceReader || !validator.matches(reader.legacyChapters(input, validator))) return false
            }
            if (!bound) return bookShelfDao.bindOriginal(id, shelf.entryId, format.name, chapters.size, sha256) == 1
            if (missing.isEmpty()) return true
            bookStore.publishChapters(staging, location, missing.toList()) {
                val current = bookShelfRepository.getBookWithDetails(id)
                check(current?.entryId == shelf.entryId && current.originalSha256 == sha256 &&
                    current.chapterList == shelf.chapterList
                ) { "修复期间书架条目已变更" }
                true
            }
            return true
        } finally {
            bookStore.abortImport(staging)
        }
    }

    internal data class Original(
        val file: File, val format: BookFormat, val reader: SourceReader, val md5: String, val sha256: String,
    ) {
        val metadata by lazy { reader.readMetadata(file) }
    }

    /** 摘要、元数据和章节都来自同一份副本。保留文件名，以便读取书名和作者。 */
    internal suspend fun <T> withSource(source: File, block: suspend (Original) -> T): T =
        withSource(source.name, source::inputStream, block)

    private suspend fun <T> withSource(
        name: String,
        open: () -> InputStream,
        block: suspend (Original) -> T,
    ): T = withContext(Dispatchers.IO) {
        require(name == File(name).name)
        val (format, reader) = readerFor(File(name))
        scratchDir.mkdirs()
        val temp = Files.createTempDirectory(scratchDir.toPath(), "src-").toFile()
        try {
            val file = File(temp, name)
            val (md5, sha256) = open().use { identify(it, file) }
            block(Original(file, format, reader, md5, sha256))
        } finally {
            temp.deleteRecursively()
        }
    }

    private suspend fun identify(input: InputStream, copy: File): Pair<String, String> {
        val md5 = MessageDigest.getInstance("MD5")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        copy.outputStream().use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val size = input.read(buffer)
                if (size < 0) break
                md5.update(buffer, 0, size)
                sha256.update(buffer, 0, size)
                output.write(buffer, 0, size)
            }
        }
        return md5.digest().toHexString() to sha256.digest().toHexString()
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
