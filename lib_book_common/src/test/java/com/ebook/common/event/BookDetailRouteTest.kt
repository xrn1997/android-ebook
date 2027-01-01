package com.ebook.common.event

import android.content.Context
import android.content.Intent
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.SearchBookEntity
import com.therouter.router.Navigator
import com.therouter.router.RouteItem
import com.therouter.router.addRouteItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookDetailRouteTest {
    @Before
    fun registerDetail() {
        addRouteItem(RouteItem(KeyCode.Book.DETAIL_PATH, "example.Detail", "", ""))
    }

    private fun Navigator.roundTrip(): Intent {
        val parcel = Parcel.obtain()
        try {
            createIntent(ApplicationProvider.getApplicationContext<Context>()).writeToParcel(parcel, 0)
            assertTrue(parcel.dataSize() < 64 * 1024)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel).apply {
                setExtrasClassLoader(SearchBookEntity::class.java.classLoader)
            }
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `书架详情可从小尺寸 Intent 恢复含超长请求体的条目身份`() {
        val book = BookShelfSummary("书".repeat(600_000), "edition", "书", null, null, 0, 1, null)
        assertEquals(book.entryId, book.detailRoute().roundTrip().getStringExtra(RouteArgs.ENTRY_ID))
    }

    @Test
    fun `连续打开两本书后仍可从各自的 Intent 恢复书源和地址且不携带超长简介`() {
        val books = listOf(
            SearchBookEntity(noteUrl = "book?a=1&b=2", tag = "A", name = "甲", desc = "文".repeat(600_000)),
            SearchBookEntity(noteUrl = "other", tag = "B", name = "乙"),
        )
        val routes = books.map { checkNotNull(it.detailRoute()) }
        for ((book, route) in books.zip(routes)) {
            val saved = checkNotNull(route.roundTrip().searchBook())
            assertEquals(book.tag to book.noteUrl, saved.tag to saved.noteUrl)
            assertEquals(book.name, saved.name)
        }
    }
}
