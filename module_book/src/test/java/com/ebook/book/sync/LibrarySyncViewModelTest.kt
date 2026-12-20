package com.ebook.book.sync

import com.ebook.api.library.LibraryBook
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncViewModelTest {
    private val shared = LibraryBook(
        7, "云山", "李四", "network", "", 0,
        "https://site.example", "https://site.example:443/book/1", false,
    )

    @Test
    fun `仅同源的分享链接可以交给本机对应书源`() {
        assertTrue(shared.canOpenLink())
        assertFalse(shared.copy(url = "https://other.example/book/1").canOpenLink())
        assertFalse(shared.copy(url = "https://site.example:8443/book").canOpenLink())
        assertFalse(shared.copy(url = "http://site.example/book/1").canOpenLink())
        assertFalse(shared.copy(url = "//site.example/book/1").canOpenLink())
        assertFalse(shared.copy(url = "https://abc@site.example/book/1").canOpenLink())
        assertFalse(shared.copy(sourceTag = "loc_book").canOpenLink())
        assertFalse(shared.copy(format = "txt").canOpenLink())
    }

    @Test
    fun `仅所有者可向其他正数 UID 授权`() {
        val owned = shared.copy(owned = true)
        assertTrue(canGrant(owned, 1, 2))
        assertFalse(canGrant(shared, 1, 2))
        assertFalse(canGrant(owned, 1, 1))
        assertFalse(canGrant(owned, 0, 2))
        assertFalse(canGrant(owned, 1, -1))
    }

    @Test
    fun `讨论按 Unicode 码点限长，空白不能发布`() {
        assertTrue("📚".repeat(1000).validComment())
        assertFalse("📚".repeat(1001).validComment())
        assertFalse("   ".validComment())
    }
}
