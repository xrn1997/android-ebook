package com.ebook.common.event

import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import com.ebook.common.R
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.SearchBookEntity
import com.therouter.TheRouter
import com.therouter.router.Navigator
import com.xrn1997.common.util.ToastUtil

fun BookShelfSummary.detailRoute(): Navigator =
    TheRouter.build(KeyCode.Book.DETAIL_PATH).withString(RouteArgs.ENTRY_ID, entryId)

fun SearchBookEntity.openBookDetail(context: Context) {
    detailRoute()?.navigation(context)
        ?: ToastUtil.showShort(context, context.getString(R.string.invalid_book_address))
}

fun Intent.searchBook(): SearchBookEntity? =
    IntentCompat.getParcelableExtra(this, RouteArgs.SEARCH_BOOK, SearchBookEntity::class.java)

internal fun SearchBookEntity.detailRoute(): Navigator? {
    // 地址决定书籍身份，不能截断。只带有界预览，详情按原地址重新加载。
    if (noteUrl.isBlank() || tag.isBlank() || noteUrl.length + tag.length > RouteArgs.MAX_LOCATOR_CHARS) return null
    val preview = SearchBookEntity(
        noteUrl = noteUrl, tag = tag,
        name = name.takeCodePoints(256), author = author.takeCodePoints(128), origin = origin.takeCodePoints(128),
        lastChapter = lastChapter.takeCodePoints(256), desc = desc.takeCodePoints(512),
        coverUrl = coverUrl.takeIf { it.length <= 2048 }.orEmpty(),
    )
    return TheRouter.build(KeyCode.Book.DETAIL_PATH).withParcelable(RouteArgs.SEARCH_BOOK, preview)
}
