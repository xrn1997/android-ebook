package com.ebook.common.event

import android.content.Context
import com.ebook.common.domain.CommentKey
import com.therouter.TheRouter
import com.therouter.router.Navigator

/** 跨模块 Intent 参数。 */
object RouteArgs {
    // 给同一笔 Binder 事务中的其他参数和页面状态留空间。身份字段不截断。
    const val MAX_LOCATOR_CHARS = 16 * 1024
    private const val MAX_COMMENT_LABEL = 200

    const val CHAPTER_NAME = "chapterName"
    const val BOOK_NAME = "bookName"

    /** 查询按关联键取并集，写入只用显式主键。 */
    const val COMMENT_KEY = "commentKey"
    const val PRIMARY_COMMENT_KEY = "primaryCommentKey"

    internal const val SEARCH_BOOK = "searchBook"
    const val ENTRY_ID = "entryId"
    const val RESUME_NOTE_URL = "resumeNoteUrl"

    fun chapterComments(
        primary: String?,
        chapterName: String?,
        bookName: String?,
        related: Sequence<String> = emptySequence(),
    ): Navigator = TheRouter.build(KeyCode.Book.COMMENT_PATH).apply {
        val filter = CommentKey.forQuery(sequenceOf(primary.orEmpty()) + related).joinToString(",")
        if (filter.length > MAX_LOCATOR_CHARS) return@apply
        withString(COMMENT_KEY, filter)
        withString(PRIMARY_COMMENT_KEY, primary)
        withString(CHAPTER_NAME, chapterName?.takeCodePoints(MAX_COMMENT_LABEL))
        withString(BOOK_NAME, bookName?.takeCodePoints(MAX_COMMENT_LABEL))
    }
}

internal fun String.takeCodePoints(max: Int): String =
    if (codePointCount(0, length) <= max) this
    else substring(0, offsetByCodePoints(0, max))

/** 用 createIntent 探测路由是否已装配，避免启动或进程重建期被异步路由表误判为缺失。 */
fun Context.hasRoute(path: String): Boolean =
    TheRouter.build(path).createIntent(this).component != null
