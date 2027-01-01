package com.ebook.common.store

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.text.TextNormalizer
import com.ebook.common.util.treeSize
import com.ebook.db.entity.ChapterAddress
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 字节含暂存文件，册数只统计正式目录。 */
data class StorageUsage(val bytes: Long, val bookCount: Int)

/** 本地书和网络缓存共用同一套文件定位。目录名只在这里从 note_url 派生（ADR-0038）。 */
class BookStore(private val booksRoot: File) {
    private val libraryLock = Mutex()
    private val network = ChapterLoads<List<String>>()
    private val content = ChapterContentCache()
    private val legacyFiles = ConcurrentHashMap<File, Map<String, File>>()
    private val activeStaging = ConcurrentHashMap.newKeySet<File>()

    /** 导入发布文件后仍持锁调用入架。用协程上下文识别这次嵌套调用，跨 IO 调度仍有效。 */
    private class LibraryChange(val store: BookStore) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<LibraryChange>
    }

    suspend fun <T> changeLibrary(block: suspend () -> T): T {
        if (currentCoroutineContext()[LibraryChange]?.store === this) return block()
        return libraryLock.withLock { withContext(LibraryChange(this)) { block() } }
    }

    fun chapterRef(bookId: String, index: Int): String =
        "$DIR_NAME/${dirName(bookId)}/${chapterFileName(index)}"

    internal suspend fun readContent(
        location: BookLocation,
        entry: ChapterEntry,
        load: suspend () -> ChapterContent?,
    ) = content.getOrLoad(cacheKey(location, entry.index, entry.contentRef), entry.forceRefresh, load)

    private fun cacheKey(location: BookLocation, index: Int, contentRef: String): String =
        "$DIR_NAME/${dirName(location.bookId)}/${fileName(location, index, contentRef)}"

    /** 换源再切回时，原来的序号可能已指向另一章。网络缓存还需区分书源和正文地址。 */
    private fun fileName(location: BookLocation, index: Int, contentRef: String): String {
        val name = chapterFileName(index)
        if (location.format != BookFormat.NETWORK || contentRef.isEmpty()) return name
        val identity = "${location.sourceUrl}\u0000$contentRef"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
        return "${name.removeSuffix(".txt")}-$digest.txt"
    }

    /** 只允许首次追更前的序号回读旧缓存。重入架时空标记禁止全部回退。 */
    internal fun startNetworkEntry(bookId: String, firstNewIndex: Int = 0) {
        val dir = File(booksRoot, dirName(bookId))
        if (!dir.isDirectory) return
        val marker = File(dir, BY_REF)
        if (firstNewIndex == 0) marker.writeText("")
        else if (!marker.exists()) marker.writeText(firstNewIndex.toString())
    }

    private fun legacyLimit(location: BookLocation): Int {
        if (!location.allowLegacyCache) return 0
        val marker = File(bookDir(location), BY_REF)
        if (!marker.exists()) return Int.MAX_VALUE
        return try {
            if (marker.length() == 0L) 0 else marker.readText().toIntOrNull() ?: 0
        } catch (_: IOException) {
            0 // 并发清理或标记不可读时，不能确认旧文件归属。
        }
    }

    fun matchesChapterRef(bookId: String, index: Int, ref: String): Boolean =
        ref.substringBeforeLast('/') == "$DIR_NAME/${dirName(bookId)}" &&
            asciiDigits(ref.substringAfterLast('/')) == chapterFileName(index)

    fun bookDir(location: BookLocation): File = File(booksRoot, dirName(location.bookId))

    /** 旧版文件名可能含本地数字。优先使用该章有效的旧引用，再取新名，最后兼容未记录文件名的缓存。 */
    fun chapterFile(location: BookLocation, index: Int, ref: String = ""): File =
        chapterFile(location, index, ref) { legacyLimit(location) }

    private inline fun chapterFile(location: BookLocation, index: Int, ref: String, limit: () -> Int): File {
        val dir = bookDir(location)
        if (location.format == BookFormat.NETWORK && ref.isNotEmpty()) {
            val file = File(dir, fileName(location, index, ref))
            if (file.exists() || index >= limit()) return file
            return legacyChapterFile(dir, index).takeIf { it.isFile } ?: file
        }
        return legacyChapterFile(dir, index, ref)
    }

    private fun legacyChapterFile(dir: File, index: Int, ref: String = ""): File {
        val name = chapterFileName(index)
        val canonical = File(dir, name)
        if (ref.startsWith("$DIR_NAME/${dir.name}/")) {
            val oldName = ref.substringAfterLast('/')
            if (oldName != name && asciiDigits(oldName) == name) {
                File(dir, oldName).takeIf { it.isFile }?.let { return it }
            }
        }
        if (canonical.exists() || !dir.isDirectory) return canonical
        // 网络书批量查询缓存时，不能每个未下载的章节都遍历整本目录。
        val aliases = legacyFiles.computeIfAbsent(dir) {
            it.listFiles().orEmpty().asSequence()
                .filter { file -> file.name.any { ch -> ch.isDigit() && ch !in '0'..'9' } && file.isFile }
                .sortedBy { file -> file.name }
                .associateBy { file -> asciiDigits(file.name) }
        }
        return aliases[name]?.takeIf { it.isFile } ?: canonical
    }

    fun hasChapter(location: BookLocation, index: Int, contentRef: String = ""): Boolean =
        chapterFile(location, index, contentRef).hasContent(location)

    private fun File.hasContent(location: BookLocation) =
        isFile && (location.format != BookFormat.NETWORK || length() > 0)

    /** 整书统计只核对来源、正文引用和文件长度，避免逐章解码。 */
    suspend fun cachedChapterIndices(location: BookLocation, chapters: Sequence<ChapterAddress>): Set<Int> {
        val names = bookDir(location).list() ?: return emptySet()
        val context = currentCoroutineContext()
        val candidates = names.mapNotNullTo(hashSetOf()) { name ->
            context.ensureActive()
            if (name.startsWith('c') && name.endsWith(".txt")) {
                name.substring(1).takeWhile(Char::isDigit).toIntOrNull()
            } else null
        }
        if (candidates.isEmpty()) return emptySet()
        val limit by lazy { legacyLimit(location) }
        return buildSet {
            for ((index, ref) in chapters) {
                context.ensureActive()
                if (index in candidates && chapterFile(location, index, ref) { limit }.hasContent(location)) {
                    add(index)
                }
            }
        }
    }

    // 只用清洗结果判断可读性，章文件仍保留原文。
    private fun List<String>.isReadable() = any { TextNormalizer.cleanParagraph(it).isNotEmpty() }

    internal fun cachedNetworkChapter(location: BookLocation, index: Int, contentRef: String): List<String>? =
        try {
            readParagraphs(location, index, contentRef).takeIf { it.isReadable() }
        } catch (_: IOException) {
            // 包含严格 UTF-8 解码失败。按缺章处理，让普通下载也有机会修复。
            null
        }

    /** 阅读与下载共享抓取。只返回可读的旧副本或本次实际发布的正文。 */
    internal suspend fun loadNetworkChapter(
        location: BookLocation,
        index: Int,
        contentRef: String,
        forceRefresh: Boolean,
        fetch: suspend () -> List<String>,
    ): List<String> {
        val key = cacheKey(location, index, contentRef)
        fun cached() = cachedNetworkChapter(location, index, contentRef)
        return network.load(key, forceRefresh, whileRefreshing = ::cached) { publish ->
            if (!forceRefresh) cached()?.let { return@load it }
            val paragraphs = fetch()
            if (!paragraphs.isReadable()) return@load emptyList()
            val publisher = currentCoroutineContext()
            val published = stageChapter(
                bookDir(location), key.substringAfterLast('/'), paragraphs.joinToString("\n"), publish,
            ) { replace -> content.replaceFile(key, publisher, replace) }
            // 普通读取可能被同时进行的强刷取代。只交付已落盘的版本，不能把强刷失败伪装成成功。
            when {
                published -> paragraphs
                forceRefresh -> emptyList()
                else -> network.awaitRefresh(key) ?: cached().orEmpty()
            }
        }
    }

    fun writeChapter(location: BookLocation, index: Int, paragraphs: List<String>) {
        writeChapterRaw(bookDir(location), index, paragraphs.joinToString("\n"))
    }

    /** 补章必须能读出完整的 UTF-8。缺文件或解码失败时抛出，合法空章仍能原样复制。 */
    fun requireChapter(location: BookLocation, index: Int, ref: String): String =
        chapterFile(location, index, ref).readBytes().decodeToString(throwOnInvalidSequence = true)

    fun readParagraphs(location: BookLocation, index: Int, ref: String = ""): List<String> {
        val file = chapterFile(location, index, ref)
        if (!file.isFile) return emptyList()
        return readParagraphs(file)
    }

    private fun readParagraphs(file: File) =
        file.readBytes().decodeToString(throwOnInvalidSequence = true).split('\n').filter { it.isNotEmpty() }

    fun beginImport(bookId: String): File =
        File(booksRoot, "${dirName(bookId)}-${UUID.randomUUID()}$TMP_SUFFIX").also {
            if (!it.mkdirs()) throw IOException("无法创建书籍暂存目录")
        }

    fun writeChapterRaw(dir: File, index: Int, text: String) {
        stageChapter(dir, chapterFileName(index), text)
    }

    private fun stageChapter(
        dir: File,
        name: String,
        text: String,
        publish: (() -> Unit) -> Boolean = { commit ->
            commit()
            true
        },
        replaceFile: (() -> Unit) -> Unit = { it() },
    ): Boolean {
        var staging: File? = null
        publish {
            dir.mkdirs()
            staging = File.createTempFile(CHAPTER_TMP_PREFIX, TMP_SUFFIX, dir).also(activeStaging::add)
        }
        val temp = staging ?: return false
        try {
            temp.writeText(text, Charsets.UTF_8)
            return publish {
                replaceFile {
                    Files.move(temp.toPath(), File(dir, name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                }
            }
        } finally {
            activeStaging.remove(temp)
            temp.delete()
        }
    }

    fun writeCover(targetDir: File, ext: String, bytes: ByteArray) {
        File(targetDir, "cover.$ext").writeBytes(bytes)
    }

    /** 调用方已在锁内确认书架没有这个条目。只允许同一文件系统内整目录提交。 */
    fun commitImport(staging: File, bookId: String) {
        val target = File(booksRoot, dirName(bookId))
        if (target.exists() && !target.deleteRecursively()) throw IOException("无法清理上次导入残留")
        Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE)
        legacyFiles.remove(target)
    }

    fun abortImport(staging: File) {
        staging.deleteRecursively()
    }

    /**
     * 仅发布缺少的章。进程中断留下的同内容文件可复用，已有不同内容绝不覆盖。
     * 数据库回滚时只撤销本次新建的文件，提交成功后取消也不能撤销正文。
     */
    suspend fun publishChapters(
        staging: File,
        location: BookLocation,
        indices: List<Int>,
        commit: suspend () -> Boolean,
    ): Boolean {
        val created = mutableListOf<File>()
        var committed = false
        try {
            bookDir(location).mkdirs()
            for (index in indices) {
                currentCoroutineContext().ensureActive()
                val source = File(staging, chapterFileName(index))
                val target = chapterFile(location, index)
                if (target.exists()) {
                    if (!target.isFile || !source.readBytes().contentEquals(target.readBytes())) {
                        throw IOException("补入的章节与已有正文冲突")
                    }
                    continue
                }
                Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
                created += target
            }
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                commit().also { committed = it }
            }
        } finally {
            if (!committed) created.forEach { it.delete() }
        }
    }

    internal fun invalidateChapters(bookId: String) {
        network.invalidate(cacheMarker(bookId))
        content.invalidateBook(bookId)
    }

    fun deleteBook(location: BookLocation) = deleteDirectory(bookDir(location))

    private fun deleteDirectory(directory: File) {
        val marker = "/${directory.name}/"
        network.invalidate(marker)
        try {
            directory.deleteRecursively()
        } finally {
            // 清理期间仍可能有读者从磁盘读到旧文件，删除结束后再淘汰内存与在途读取。
            legacyFiles.remove(directory)
            content.invalidate(marker)
        }
    }

    fun storageUsage(): StorageUsage {
        var bytes = 0L
        var books = 0
        for (entry in booksRoot.listFiles().orEmpty()) {
            if (entry.isDirectory) {
                if (!entry.name.endsWith(TMP_SUFFIX)) books++
                bytes += entry.treeSize()
            } else {
                bytes += entry.length()
            }
        }
        return StorageUsage(bytes, books)
    }

    /** 快照只筛选候选。删除前在导入共用的锁内复查，避开正在写的暂存目录、刚提交的书和在写临时章文件。 */
    suspend fun reconcile(liveBookIds: suspend () -> Collection<String>) {
        suspend fun liveDirs() = liveBookIds().mapTo(hashSetOf()) { dirName(it) }
        val snapshot = liveDirs()
        val entries = booksRoot.listFiles().orEmpty()
        val candidates = entries.filter { it.name !in snapshot }
        val orphanTemps = entries
            .filter { it.isDirectory && it.name in snapshot }
            .flatMap { dir ->
                dir.listFiles().orEmpty().filter { it.isFile && it.isChapterTemp() && it !in activeStaging }
            }
        if (candidates.isEmpty() && orphanTemps.isEmpty()) return
        changeLibrary {
            val confirmed = liveDirs()
            candidates.filterNot { it.name in confirmed }.forEach(::deleteDirectory)
            orphanTemps.filter { it !in activeStaging }.forEach { it.delete() }
        }
    }

    private fun File.isChapterTemp(): Boolean =
        name.startsWith(CHAPTER_TMP_PREFIX) && name.endsWith(TMP_SUFFIX)

    companion object {
        const val DIR_NAME = "books"
        private const val BY_REF = ".by-ref"
        private const val CHAPTER_TMP_PREFIX = ".chapter-"
        private const val TMP_SUFFIX = ".tmp"
        private const val ILLEGAL_DIR_CHARS = "/\\:*?\"<>|\u0000"

        fun chapterFileName(index: Int): String = "c${index.toString().padStart(5, '0')}.txt"

        private fun asciiDigits(name: String): String = buildString {
            name.forEach { append(it.digitToIntOrNull()?.digitToChar() ?: it) }
        }

        private fun dirName(bookId: String): String = when {
            bookId.isBlank() || bookId == "." || bookId == ".." ||
                bookId.endsWith(TMP_SUFFIX) || bookId.any { it in ILLEGAL_DIR_CHARS } ->
                MessageDigest.getInstance("MD5").digest(bookId.toByteArray()).toHexString()
            else -> bookId
        }

        fun cacheMarker(bookId: String): String = "/${dirName(bookId)}/"
    }
}
