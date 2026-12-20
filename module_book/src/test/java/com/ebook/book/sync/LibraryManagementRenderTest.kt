package com.ebook.book.sync

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryGrant
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.common.ui.preview.AppPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class LibraryManagementRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val book = LibraryBook(1, "云山", "甲", "epub", "", 321L, "", "", true)
    private val owner = LibrarySyncState(userId = 1, books = listOf(book), discussion = book)
    private val events = mutableListOf<LibraryIntent>()

    private fun node(id: Int) = rule.onNodeWithText(rule.activity.getString(id))

    private fun confirmation(uid: String, action: Int) = rule.onNodeWithText(
        rule.activity.getString(R.string.library_confirm_access, uid, rule.activity.getString(action)),
    )

    @Test
    fun `授权名单显示用户名和 UID，取消撤销不派发，再次确认只针对选中的读者`() {
        var state by mutableStateOf(owner)
        rule.setContent { AppPreview { LibraryDiscussion(state, book) { events.add(it) } } }
        node(R.string.library_share).performClick()
        rule.runOnIdle {
            assertEquals(LibraryIntent.ManageAccess(requireNotNull(owner.ownedBook)), events.single())
            events.clear()
            state = owner.copy(access = BookAccess(listOf(LibraryGrant(8, "读者甲"))))
        }
        rule.onNodeWithText("读者甲").assertIsDisplayed()
        rule.onNodeWithText("UID 8").assertIsDisplayed()
        node(R.string.library_revoke).performClick()
        confirmation("8", R.string.library_revoke).assertIsDisplayed()
        node(CommonR.string.cancel).performClick()
        assertTrue(events.isEmpty())
        node(R.string.library_revoke).performClick()
        node(R.string.confirm).performClick()
        rule.runOnIdle {
            assertEquals(LibraryIntent.Share(requireNotNull(owner.ownedBook), 8, false), events.single())
        }
    }

    @Test
    fun `添加读者先核验 UID，确认前不发起授权`() {
        val state = owner.copy(access = BookAccess())
        rule.setContent { AppPreview { LibraryDiscussion(state, book) { events.add(it) } } }
        node(R.string.library_add_reader).performClick()
        node(R.string.library_receiver).performTextReplacement("1")
        node(R.string.library_grant).assertIsNotEnabled()
        node(R.string.library_receiver).performTextReplacement("9")
        node(R.string.library_grant).performClick()
        confirmation("9", R.string.library_grant).assertIsDisplayed()
        assertTrue(events.isEmpty())
        node(R.string.confirm).performClick()
        rule.runOnIdle {
            assertEquals(LibraryIntent.Share(requireNotNull(owner.ownedBook), 9, true), events.single())
        }
    }

    @Test
    fun `删除前展示讨论进度授权与副本说明，切换访客后确认框和管理入口一并消失`() {
        var state by mutableStateOf(owner)
        rule.setContent {
            AppPreview { LibraryDiscussion(state, requireNotNull(state.discussion)) { events.add(it) } }
        }
        node(R.string.library_delete_book).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.library_delete_impact, book.title)).assertIsDisplayed()
        node(R.string.library_delete_confirm).assertIsDisplayed()
        assertTrue(events.isEmpty())
        rule.runOnIdle {
            val guest = book.copy(owned = false)
            state = LibrarySyncState(userId = 3, books = listOf(guest), discussion = guest)
        }
        node(R.string.library_delete_confirm).assertDoesNotExist()
        node(R.string.library_delete_book).assertDoesNotExist()
        node(R.string.library_share).assertDoesNotExist()
        node(R.string.library_visibility).assertIsDisplayed()
        rule.runOnIdle { state = owner }
        node(R.string.library_delete_book).performClick()
        node(R.string.library_delete_confirm).performClick()
        rule.runOnIdle {
            assertEquals(LibraryIntent.DeleteBook(requireNotNull(owner.ownedBook)), events.single())
        }
    }

    @Test
    fun `列表仅为 TXT EPUB 和网络书提供进度入口，访客可打开自己的进度`() {
        var current by mutableStateOf(book)
        val opened = mutableListOf<LibraryBook>()
        rule.setContent {
            AppPreview { LibraryBookRow(current, true, {}, {}, { opened.add(it) }) }
        }
        for (format in listOf("txt", "epub", "network")) {
            val shared = book.copy(format = format, owned = false)
            rule.runOnIdle { current = shared }
            node(R.string.library_sync_progress).performClick()
            rule.runOnIdle { assertEquals(shared, opened.last()) }
        }
        rule.runOnIdle { current = book.copy(format = "pdf") }
        node(R.string.library_sync_progress).assertDoesNotExist()
        node(R.string.library_save).assertIsDisplayed()
    }
}
