package com.ebook.common.repository

import com.ebook.common.domain.CommentKey
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.BookGroupDao
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.event.DBCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** 书架行、元数据、目录和评论键同笔提交。事件只描述已提交的变化。 */
internal class ShelfEntryStore(
    private val bookShelfDao: BookShelfDao,
    private val bookInfoDao: BookInfoDao,
    private val chapterListDao: ChapterListDao,
    private val bookGroupDao: BookGroupDao,
    private val downloads: DownloadChapterDao,
    private val transactions: WriteTransactionRunner,
    private val events: MutableSharedFlow<BookShelfEvent>,
    private val startNetworkEntry: (String, Int) -> Unit = { _, _ -> },
) {

    private val progressLock = Mutex()

    /** 离页时捕获标量，再按调用顺序排队。用户可以回读，章页大小不能代表保存顺序。 */
    suspend fun saveProgress(entry: BookShelfEntity) {
        val requested = entry.copy(bookInfo = null, chapterList = emptyList())
        progressLock.withLock {
            withContext(Dispatchers.IO) {
                val saved = transactions.run { updateProgress(requested) }
                if (saved != null) events.emit(BookShelfEvent.ProgressUpdated(saved))
            }
        }
    }

    private suspend fun updateProgress(request: BookShelfEntity): BookShelfEntity? {
        val current = currentEntry(request) ?: return null
        val count = chapterListDao.countForBook(current.noteUrl)
        // 空目录没有可钳的上界。位置被修正后，不能沿用原章节的语义锚点。
        val position = if (count == 0) request.durChapter else request.durChapter.coerceIn(0, count - 1)
        val anchor = request.takeIf { position == it.durChapter }
        val saved = current.copy(
            durChapter = position,
            durChapterPage = request.durChapterPage,
            finalDate = System.currentTimeMillis(),
            progressRef = anchor?.progressRef,
            progressOffset = anchor?.progressOffset,
            progressContext = anchor?.progressContext,
        )
        val rows = bookShelfDao.updateProgress(
            saved.noteUrl, saved.entryId, saved.durChapter, saved.durChapterPage, saved.finalDate,
            saved.progressRef, saved.progressOffset, saved.progressContext,
        )
        return saved.takeIf { rows == 1 }
    }

    private suspend fun <T> commitAndNotify(block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) { block() }
    }

    /** 同键重入只认库内条目，不能把打开页面时的旧进度、目录或校准值写回去。 */
    suspend fun add(entry: BookShelfEntity): BookShelfEntity = commitAndNotify {
        var added = false
        val stored = transactions.run {
            val current = bookShelfDao.getBookByUrl(entry.noteUrl)
            if (current == null) {
                added = true
                writeEntry(entry)
            } else {
                if (current.tag != entry.tag) throw BookAlreadyOnShelfException(entry.noteUrl)
                val existing = current.copy(
                    bookInfo = bookInfoDao.getBookInfoByUrl(current.noteUrl),
                    chapterList = chapterListDao.getChaptersForBook(current.noteUrl),
                )
                keysWithRepairs(existing)
                existing
            }
        }
        if (added) events.emit(BookShelfEvent.Added(stored))
        stored
    }

    /** 解析可能跨越一次删除或换源，写入时必须仍是发起请求的那一版条目。 */
    suspend fun currentEntry(expected: BookShelfEntity): BookShelfEntity? =
        bookShelfDao.getBookByUrl(expected.noteUrl)?.takeIf {
            it.entryId == expected.entryId && it.tag == expected.tag
        }

    /** 父行、目录和检查时间必须基于同一份快照。序号可能有洞，追加只能从最大值之后开始。 */
    suspend fun appendRemote(
        expected: BookShelfEntity,
        remote: List<ChapterListEntity>,
    ): ChapterSyncResult = commitAndNotify {
        val url = expected.noteUrl
        var updated: BookShelfEntity? = null
        val result = transactions.run {
            val current = currentEntry(expected) ?: return@run ChapterSyncResult.StaleEntry
            val info = bookInfoDao.getBookInfoByUrl(url) ?: return@run ChapterSyncResult.StaleEntry
            val local = chapterListDao.getChaptersForBook(url)
            if (remote.isEmpty() && local.isNotEmpty()) {
                return@run ChapterSyncResult.Failed(IllegalStateException("远端目录为空"))
            }
            val now = System.currentTimeMillis()
            val outcome = when (val diff = ChapterTocDiff.diff(local, remote)) {
                TocDiff.UpToDate -> ChapterSyncResult.UpToDate
                TocDiff.Diverged -> ChapterSyncResult.Diverged
                is TocDiff.Appendable -> {
                    val next = (local.maxOfOrNull { it.durChapterIndex } ?: -1) + 1
                    val rows = diff.tail.mapIndexed { offset, chapter ->
                        chapter.copy(noteUrl = url, tag = current.tag, durChapterIndex = next + offset)
                    }
                    // 旧库可能只剩已丢失尾章的序号文件。新目录可见前先限定它们的回读范围。
                    startNetworkEntry(url, next)
                    chapterListDao.insertAll(rows)
                    updated = current.copy(bookInfo = info.copy(finalRefreshData = now), chapterList = local + rows)
                    ChapterSyncResult.Appended(rows)
                }
            }
            bookInfoDao.setFinalRefreshData(url, now)
            outcome
        }
        updated?.let { events.emit(BookShelfEvent.ChaptersUpdated(it)) }
        result
    }

    suspend fun replaceRows(
        newEntry: BookShelfEntity,
        oldEntry: BookShelfEntity,
    ): BookShelfEntity = commitAndNotify {
        val preview = oldEntry.entryId.isEmpty()
        val stored = transactions.run {
            if (bookShelfDao.getBookByUrl(newEntry.noteUrl) != null) {
                throw BookAlreadyOnShelfException(newEntry.noteUrl)
            }
            // 试读时没有旧条目。若另一入口已将原书入架，本次选择无权移除它。
            if (preview) {
                check(bookShelfDao.getBookByUrl(oldEntry.noteUrl) == null) { "试读书籍已入架" }
                return@run writeEntry(newEntry)
            }
            val current = checkNotNull(currentEntry(oldEntry)) { "待换源的书架条目已变更" }
            val added = writeEntry(newEntry.copy(matchName = current.matchName, matchAuthor = current.matchAuthor))
            absorbKeysInto(added.noteUrl, bookGroupDao.getAllForNoteUrl(current.noteUrl))
            deleteEntryRows(current.noteUrl)
            added
        }
        if (!preview) events.emit(BookShelfEvent.Removed(oldEntry))
        events.emit(BookShelfEvent.Added(stored))
        stored
    }

    suspend fun remove(
        entry: BookShelfEntity,
        replacement: ImportReplacement? = null,
    ): Boolean = commitAndNotify {
        val removed = transactions.run {
            checkNotNull(currentEntry(entry)) { "待移除的书架条目已变更" }
            if (replacement != null) {
                val target = replacement.book
                require(entry.noteUrl != target.noteUrl)
                checkNotNull(currentEntry(target)) { "替代书已变更" }
                // 等待用户确认时任一方都可能被重新校准，入架身份不会随之变化。
                val keys = bookGroupDao.getAllForNoteUrl(entry.noteUrl)
                val targetKeys = bookGroupDao.getAllForNoteUrl(target.noteUrl)
                if (keys.singleOrNull { it.isPrimary }?.commentKey != replacement.commentKey ||
                    targetKeys.singleOrNull { it.isPrimary }?.commentKey != replacement.commentKey
                ) return@run false
                absorbKeysInto(target.noteUrl, keys)
            }
            deleteEntryRows(entry.noteUrl)
            true
        }
        if (removed) events.emit(BookShelfEvent.Removed(entry))
        removed
    }

    /** 摘要读取后元数据可能已补齐，只有事务内仍孤立的条目才能清理。 */
    suspend fun deleteOrphan(noteUrl: String) {
        transactions.run {
            if (bookInfoDao.getBookInfoByUrl(noteUrl) != null) return@run
            deleteEntryRows(noteUrl)
        }
    }

    /** 文件暂存期间允许阅读。事务中复核两本书的身份和完整目录，沿用最新进度和校准值。 */
    suspend fun appendTailAndRemove(
        old: BookShelfEntity,
        source: BookShelfEntity,
        tail: List<ChapterListEntity>,
    ): Boolean = commitAndNotify {
        val merged = transactions.run {
            val current = verifyLocal(old)
            val incoming = verifyLocal(source)
            if (!canRetire(incoming, current)) return@run false
            if (tail.isNotEmpty()) {
                chapterListDao.insertAll(tail)
                if (current.originalSha256 != null) bookShelfDao.insert(current.copy(originalSha256 = null))
            }
            deleteEntryRows(source.noteUrl)
            true
        }
        if (merged) events.emit(BookShelfEvent.Removed(source))
        merged
    }

    /** 重试合并时，原导入条目可能已经在使用。只允许移除未读、未校准且仅有相同主键的来源。 */
    private suspend fun canRetire(source: BookShelfEntity, target: BookShelfEntity): Boolean {
        if (source.durChapter != 0 || source.durChapterPage != DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN ||
            source.progressRef != null || source.progressOffset != null || source.progressContext != null ||
            source.matchName != null || source.matchAuthor != null
        ) return false
        val key = bookGroupDao.getAllForNoteUrl(source.noteUrl).singleOrNull() ?: return false
        val primary = bookGroupDao.getAllForNoteUrl(target.noteUrl).singleOrNull { it.isPrimary }
        return key.isPrimary && key.commentKey == primary?.commentKey
    }

    private suspend fun verifyLocal(snapshot: BookShelfEntity): BookShelfEntity {
        val current = checkNotNull(currentEntry(snapshot)) { "补章条目已变更" }
        check(current.tag == BookShelfEntity.LOCAL_TAG && current.originalSha256 == snapshot.originalSha256 &&
            chapterListDao.getChaptersForBook(snapshot.noteUrl) == snapshot.chapterList
        ) { "补章目录已变更" }
        return current
    }

    /** 每次新建都分配新身份，包括删除后用旧快照重加。调用方持有的旧快照不随之改变。 */
    private suspend fun writeEntry(entry: BookShelfEntity): BookShelfEntity {
        val info = checkNotNull(entry.bookInfo) { "书架条目缺少书籍信息" }
        val refs = hashSetOf<String>()
        val chapters = entry.chapterList.map { chapter ->
            require(refs.add(chapter.contentRef)) { "同一书内的章节定位符重复" }
            chapter.copy(noteUrl = entry.noteUrl, tag = entry.tag)
        }
        val storedInfo = info.copy(
            noteUrl = entry.noteUrl, tag = entry.tag, chapterList = emptyList(),
            finalRefreshData = info.finalRefreshData.takeUnless { it == 0L } ?: System.currentTimeMillis(),
        )
        val stored = entry.copy(
            entryId = UUID.randomUUID().toString(),
            bookInfo = storedInfo,
            chapterList = chapters,
        )
        if (entry.tag != BookShelfEntity.LOCAL_TAG) startNetworkEntry(entry.noteUrl, 0)
        bookInfoDao.insert(storedInfo)
        bookShelfDao.insert(stored)
        if (chapters.isNotEmpty()) chapterListDao.insertAll(chapters)
        primaryKey(stored)?.let { setPrimary(stored.noteUrl, it) }
        return stored
    }

    /** 启动对账按条目重查，候选查询之后书籍可能已被替换。 */
    suspend fun repairPrimaryKeys() {
        for (noteUrl in bookGroupDao.booksNeedingKeyRepair()) {
            transactions.run {
                val row = bookShelfDao.getBookByUrl(noteUrl) ?: return@run
                keysWithRepairs(row.copy(bookInfo = bookInfoDao.getBookInfoByUrl(noteUrl)))
            }
        }
    }

    private fun primaryKey(entry: BookShelfEntity): String? {
        val name = (entry.matchName ?: entry.bookInfo?.name)?.takeIf { it.isNotBlank() } ?: return null
        return CommentKey.compute(name, entry.matchAuthor ?: entry.bookInfo?.author)
    }

    private suspend fun keysWithRepairs(entry: BookShelfEntity): List<BookGroupEntity> {
        val rows = bookGroupDao.getAllForNoteUrl(entry.noteUrl)
        if (rows.isNotEmpty() && rows.count { it.isPrimary } <= 1) return rows
        val key = primaryKey(entry) ?: return rows
        if (rows.isNotEmpty() && rows.none { it.isPrimary && it.commentKey == key }) return rows
        setPrimary(entry.noteUrl, key)
        return bookGroupDao.getAllForNoteUrl(entry.noteUrl)
    }

    suspend fun getBookMatch(noteUrl: String): BookMatch = transactions.run { readMatch(noteUrl) }

    private suspend fun readMatch(noteUrl: String): BookMatch {
        val entry = checkNotNull(bookShelfDao.getBookByUrl(noteUrl)) { "书架条目已移除" }
        val info = bookInfoDao.getBookInfoByUrl(noteUrl)
        val keys = keysWithRepairs(entry.copy(bookInfo = info))
        return BookMatch(
            noteUrl, entry.entryId,
            entry.matchName ?: info?.name.orEmpty(),
            entry.matchAuthor ?: info?.author.orEmpty(),
            checkNotNull(keys.singleOrNull { it.isPrimary }) { "主评论键缺失或冲突" }.commentKey,
            keys.filterNot { it.isPrimary }.mapTo(sortedSetOf()) { it.commentKey },
        )
    }

    private suspend fun checkMatch(expected: BookMatch) {
        check(readMatch(expected.noteUrl) == expected) { "书架条目或评论键已变更" }
    }

    suspend fun splitBook(expected: BookMatch, key: String): BookMatch = transactions.run {
        require(key in expected.associatedKeys)
        checkMatch(expected)
        bookGroupDao.deleteSpecific(expected.noteUrl, key)
        expected.copy(associatedKeys = expected.associatedKeys - key)
    }

    suspend fun updateMatchMeta(expected: BookMatch, name: String, author: String): String = commitAndNotify {
        val noteUrl = expected.noteUrl
        val newKey = CommentKey.compute(name, author)
        transactions.run {
            checkMatch(expected)
            check(bookShelfDao.updateMatchMeta(noteUrl, name, author) == 1) { "书架条目已移除" }
            if (newKey != expected.primaryKey) setPrimary(noteUrl, newKey)
        }
        events.emit(BookShelfEvent.MatchMetaUpdated(noteUrl))
        newKey
    }

    private suspend fun setPrimary(noteUrl: String, key: String) {
        bookGroupDao.clearPrimary(noteUrl)
        bookGroupDao.insert(BookGroupEntity(commentKey = key, noteUrl = noteUrl, isPrimary = true))
    }

    private suspend fun deleteEntryRows(noteUrl: String) {
        downloads.deleteByNoteUrl(noteUrl)
        chapterListDao.deleteChaptersForBook(noteUrl)
        bookInfoDao.deleteByUrl(noteUrl)
        bookGroupDao.deleteFor(noteUrl)
        bookShelfDao.deleteByUrl(noteUrl)
    }

    private suspend fun absorbKeysInto(targetNoteUrl: String, keys: List<BookGroupEntity>) {
        keys.forEach { row ->
            bookGroupDao.addSecondary(
                BookGroupEntity(commentKey = row.commentKey, noteUrl = targetNoteUrl, isPrimary = false)
            )
        }
    }
}
