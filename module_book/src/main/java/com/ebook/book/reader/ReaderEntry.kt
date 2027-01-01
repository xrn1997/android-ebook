package com.ebook.book.reader

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.ebook.common.domain.CommentKey
import com.ebook.common.event.RouteArgs
import com.ebook.common.repository.CommentKeys
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.therouter.router.Navigator
import java.util.UUID

private const val PENDING = "reader.pending"

// 试读目录和超长书源参数只在进程内交接一次。入口与消费都在主线程。
private val pending = mutableMapOf<String, BookReadIntent>()

internal fun Context.openReader(shelf: BookShelfEntity) {
    if (shelf.entryId.isBlank()) openOnce(BookReadIntent.AdoptBook(shelf.copy()))
    else openReader(BookReadIntent.OpenFromStore(shelf.noteUrl, shelf.entryId))
}

internal fun Context.openReader(entry: BookReadIntent.OpenFromStore) {
    if ((entry.position?.ref?.length ?: 0) > RouteArgs.MAX_LOCATOR_CHARS) {
        openOnce(entry)
    } else {
        startActivity(Intent(this, ReadBookActivity::class.java).putExtras(entry.arguments()))
    }
}

private fun Context.openOnce(entry: BookReadIntent) {
    val key = UUID.randomUUID().toString()
    pending[key] = entry
    try {
        startActivity(Intent(this, ReadBookActivity::class.java).putExtra(PENDING, key))
    } catch (failure: Exception) {
        pending.remove(key)
        throw failure
    }
}

private fun BookReadIntent.OpenFromStore.arguments(): Bundle = Bundle().apply {
    if (noteUrl != null && noteUrl.length <= RouteArgs.MAX_LOCATOR_CHARS) putString(RouteArgs.RESUME_NOTE_URL, noteUrl)
    putString(RouteArgs.ENTRY_ID, entryId)
    putBoolean("fromShelf", fromShelf)
    position?.let {
        putString("ref", it.ref)
        putInt("page", it.page)
        putInt("offset", it.anchor?.offset ?: -1)
        putString("context", it.anchor?.contextSha256)
    }
}

internal fun Intent.readerEntry(saved: Bundle? = null): BookReadIntent? {
    val args = saved ?: extras
    if (args != null && (saved != null || args.containsKey(RouteArgs.ENTRY_ID))) {
        val url = args.getString(RouteArgs.RESUME_NOTE_URL)?.takeIf(String::isNotBlank)
        val entry = args.getString(RouteArgs.ENTRY_ID)?.takeIf(String::isNotBlank) ?: return null
        val position = args.getString("ref")?.let { ref ->
            ReaderPosition(
                ref, args.getInt("page"),
                ReaderTextAnchor.parse(args.getInt("offset", -1), args.getString("context")),
            )
        }
        return BookReadIntent.OpenFromStore(url, entry, position, fromShelf = args.getBoolean("fromShelf"))
    }
    getStringExtra(PENDING)?.let { return pending.remove(it) }
    return data?.let { BookReadIntent.Import(it) }
}

internal fun BookReadViewModel.savedEntry(): Bundle? {
    val state = uiState.value
    val shelf = state.shelf ?: return null
    if (shelf.entryId.isBlank()) return null
    // 书源可把请求正文编码到章节引用。超长时回退到落库进度，不让整份状态超出 Binder 限额。
    val position = position()?.takeIf { it.ref.length <= RouteArgs.MAX_LOCATOR_CHARS }
    return BookReadIntent.OpenFromStore(shelf.noteUrl, shelf.entryId, position, fromShelf = state.needsSource).arguments()
}

/** 章评使用持久章序号。校准可能改变主键，读写键必须来自同一条目快照。 */
internal suspend fun CommentKeys.chapterCommentRoute(shelf: BookShelfEntity, chapter: ChapterListEntity): Navigator {
    val match = if (shelf.entryId.isBlank()) null else getBookMatch(shelf.noteUrl)
    check(match == null || match.entryId == shelf.entryId) { "书架条目已更换" }
    val primary = match?.primaryKey ?: run {
        val name = shelf.matchName ?: shelf.bookInfo?.name
        check(!name.isNullOrBlank()) { "缺少书名" }
        CommentKey.compute(name, shelf.matchAuthor ?: shelf.bookInfo?.author)
    }
    val suffix = "#${chapter.durChapterIndex}"
    return RouteArgs.chapterComments(
        primary + suffix, chapter.durChapterName, shelf.bookInfo?.name,
        match?.associatedKeys.orEmpty().asSequence().map { it + suffix },
    )
}
