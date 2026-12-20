package com.ebook.book.importer

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.BookSourceFile
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.analyze.local.ChapterSink
import com.ebook.common.analyze.local.SourceReader
import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.store.BookStore
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.LocBookShelfEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

internal enum class OriginalMatch { ABSENT, VERIFIED, DIFFERENT }

/**
 * 本地书籍导入流水线（spec §6）。
 *
 * 三步一次成型：**拷贝即哈希**（源文件只完整读一遍，旧实现读三遍）→ 后台切分落章文件 →
 * **一个事务**批量写索引（旧实现逐章 2 次、2000 章就是 4000 次提交）。
 *
 * 提交顺序是"先改名章文件目录、后写数据库"，反过来的话一旦数据库写入失败就会留下指向
 * 不存在目录的索引行——用户看到的是"书架上有本书但翻开空白"，比反过来那种"孤儿目录"
 * 更难解释也更难回收（孤儿目录由 [BookStore.reconcile] 静默清掉即可）。
 */
@Singleton
class LocalBookImporter @Inject constructor(
    private val bookStore: BookStore,
    /** 源文件暂存目录；生产注入 `cacheDir/import`，测试注入临时目录 */
    @ImportScratch private val scratchDir: File,
    private val readers: @JvmSuppressWildcards Map<BookFormat, SourceReader>,
    private val bookShelfDao: BookShelfDao,
    private val bookInfoDao: BookInfoDao,
    private val chapterListDao: ChapterListDao,
    private val bookShelfRepository: ShelfRepository,
) {

    /**
     * @return `new = false` 表示文件键已在书架上，可能已补章。跨端恢复另用 existingOriginal 校验
     */
    suspend fun import(source: File): LocBookShelfEntity =
        withContext(Dispatchers.IO) {
            val (format, reader) = readerFor(source)

            val staged = File(scratchDir, "src-${System.nanoTime()}.${format.extension}")
            staged.parentFile?.mkdirs()
            try {
                val (md5, sha256) = identify(source, staged)
                val existing = bookShelfDao.getBookByUrl(md5)
                if (existing != null) {
                    // chapterList/bookInfo 是 @Ignore 字段，不回填会让阅读器算出 0 页（旧实现同样的理由）
                    existing.chapterList = chapterListDao.getChaptersForBook(existing.noteUrl)
                    existing.bookInfo = bookInfoDao.getBookInfoByUrl(existing.noteUrl)
                    return@withContext LocBookShelfEntity(false, existing)
                }

                val charset = reader.probeCharset(staged)
                val meta = reader.readMetadata(BookSourceFile(source, charset))
                val staging = bookStore.beginImport(md5)
                val chapters = try {
                    reader.extractCover(BookSourceFile(staged, charset), staging)
                    val entries = reader.buildChapters(BookSourceFile(staged, charset), sink(staging, md5))
                        .toList()
                        .map { it.toRow(md5) }
                    check(entries.isNotEmpty()) { "未能从 ${source.name} 切出任何章节" }
                    bookStore.commitImport(staging, md5)
                    entries
                } catch (t: Throwable) {
                    bookStore.abortImport(staging)
                    throw t
                }
                val coverUrl = bookStore.bookDir(BookLocation(md5, format, BookShelfEntity.LOCAL_TAG))
                    .listFiles { f -> f.isFile && f.name.startsWith("cover.") }
                    ?.firstOrNull()?.absolutePath ?: String()
                val shelf = BookShelfEntity(
                    noteUrl = md5,
                    tag = BookShelfEntity.LOCAL_TAG,
                    finalDate = System.currentTimeMillis(),
                    bookFormat = format.name,
                    textCharset = charset,
                    originalSha256 = sha256,
                )
                val info = BookInfoEntity(
                    name = meta.title,
                    tag = BookShelfEntity.LOCAL_TAG,
                    noteUrl = md5,
                    chapterUrl = String(),
                    finalRefreshData = System.currentTimeMillis(),
                    coverUrl = coverUrl,
                    author = meta.author ?: DEFAULT_AUTHOR,
                    introduce = String(),
                    origin = String(),
                    status = String(),
                )
                try {
                    // 条目写入（四表 + 评论主键行）统一由 ShelfEntryStore 收在一笔事务里；
                    // 导入器只负责把文件与实体准备好。
                    shelf.chapterList = chapters
                    shelf.bookInfo = info
                    bookShelfRepository.addToShelf(shelf)
                } catch (e: CancellationException) {
                    // 取消不是库写失败：addToShelf 在事务提交后才发事件，事件阶段被取消时
                    // 事务可能已落库；此时删文件会把已入库的书变成空壳。未提交留下的孤儿
                    // 文件目录由 BookStore 对账回收。
                    throw e
                } catch (t: Throwable) {
                    // 库写不进去就把章文件一并撤掉，别在磁盘上留一本"库里不存在"的书
                    bookStore.deleteBook(BookLocation(md5, format, BookShelfEntity.LOCAL_TAG))
                    throw t
                }

                LocBookShelfEntity(true, shelf)
            } finally {
                staged.delete()
            }
        }

    /**
     * 轻量解析源文件的书名/作者，不做章节切分、不写数据库。
     *
     * 供导入前判重使用：拿到标题与作者即可算 `comment_key`，与书架各条目的当前主键比对
     * （见 `DuplicateBookDetector.findMatchesFor`），命中时让用户处置，避免盲目产生重复条目。
     *
     * 直读源文件、不做暂存拷贝：[SourceReader.probeCharset] 只吃文件头部若干字节，
     * [SourceReader.readMetadata] 也只读元数据，整本拷贝（6MB 量级）换不来任何一致性，
     * 还违背 spec §6「源文件只完整读一遍」。
     */
    suspend fun parseMetadata(source: File): ParsedBookMeta = withContext(Dispatchers.IO) {
        val (_, reader) = readerFor(source)
        val charset = reader.probeCharset(source)
        val meta = reader.readMetadata(BookSourceFile(source, charset))
        ParsedBookMeta(title = meta.title, author = meta.author ?: DEFAULT_AUTHOR)
    }

    /** 按扩展名定格式并取对应 reader；导入与轻量解析共用同一份路由规则 */
    private fun readerFor(source: File): Pair<BookFormat, SourceReader> {
        val format = BookFormat.fromExtension(source.extension)
            ?: throw IllegalArgumentException("不支持的本地书格式：${source.extension}")
        val reader = readers[format]
            ?: throw IllegalStateException("没有 $format 的解析器，可用格式：${readers.keys}")
        return format to reader
    }

    /** 往暂存目录写章文件，返回的是**改名后**的 content_ref（暂存目录只是物理位置） */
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

    /**
     * 旧书架只有旧文件键，不能据此推断用户是否补过章。按原编码重切下载的原件，
     * 逐章核对目录、正文和文件键，确认一致才补摘要。此路径从不覆盖切章文件。
     */
    internal suspend fun verifyOriginal(source: File, expectedSha256: String): Boolean =
        existingOriginal(source, expectedSha256) == OriginalMatch.VERIFIED

    internal suspend fun existingOriginal(source: File, expectedSha256: String): OriginalMatch =
        withContext(Dispatchers.IO) {
            val (format, reader) = readerFor(source)
            val (md5, sha256) = identify(source)
            if (sha256 != expectedSha256) return@withContext OriginalMatch.DIFFERENT
            val shelf = bookShelfDao.getBookByUrl(md5) ?: return@withContext OriginalMatch.ABSENT
            if (shelf.tag != BookShelfEntity.LOCAL_TAG || shelf.bookFormat != format.name) return@withContext OriginalMatch.DIFFERENT
            if (shelf.originalSha256 != null) {
                return@withContext if (shelf.originalSha256 == sha256) OriginalMatch.VERIFIED else OriginalMatch.DIFFERENT
            }
            val chapters = chapterListDao.getChaptersForBook(md5)
            if (chapters.isEmpty()) return@withContext OriginalMatch.DIFFERENT
            val location = BookLocation(md5, format, BookShelfEntity.LOCAL_TAG)
            var matched = true
            val validator = object : ChapterSink {
                override suspend fun write(index: Int, paragraphs: List<String>): String {
                    val stored = bookStore.chapterFile(location, index)
                    if (!stored.isFile || stored.readText() != paragraphs.joinToString("\n")) matched = false
                    return bookStore.chapterRef(md5, index)
                }
            }
            val file = BookSourceFile(source, shelf.textCharset ?: reader.probeCharset(source))
            val parsed = reader.buildChapters(file, validator).toList().map { it.toRow(md5) }
            val confirmed = matched && parsed == chapters &&
                bookShelfDao.bindOriginal(md5, format.name, chapters.size, sha256) == 1
            if (confirmed) OriginalMatch.VERIFIED else OriginalMatch.DIFFERENT
        }

    /** 原有本地键和跨端原件摘要在一次读取中计算。导入时同时暂存，验证时仅计算摘要。 */
    private fun identify(from: File, copy: File? = null): Pair<String, String> {
        val md5 = MessageDigest.getInstance("MD5")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        from.inputStream().use { input ->
            copy?.outputStream().use { output ->
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    md5.update(buffer, 0, size)
                    sha256.update(buffer, 0, size)
                    output?.write(buffer, 0, size)
                }
            }
        }
        return md5.digest().toHexString() to sha256.digest().toHexString()
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        /** 仅用于显示；不参与 comment_key 计算（见 CommentKey 的占位词处理） */
        const val DEFAULT_AUTHOR = "侠名"
    }
}
