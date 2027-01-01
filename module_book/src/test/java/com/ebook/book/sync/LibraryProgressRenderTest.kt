package com.ebook.book.sync

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryPosition
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.common.ui.preview.AppPreview
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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
class LibraryProgressRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val book = LibraryBook(5, "云山", "甲", "epub", "b".repeat(64), 321L, "", "", false)
    private val local = BookShelfEntity(
        "local", tag = BookShelfEntity.LOCAL_TAG, bookFormat = "EPUB", originalSha256 = book.sha256,
        chapterList = listOf(
            ChapterListEntity("local", 0, "intro", "序章", BookShelfEntity.LOCAL_TAG),
            ChapterListEntity("local", 1, "island", "海岛", BookShelfEntity.LOCAL_TAG),
        ),
    )
    private val remote = LibraryPosition(
        book.id, 4, requireNotNull(ChapterPosition.local(local.copy(durChapter = 1))).locator(),
        "2026-12-19T01:00:00Z",
    )
    private val review = ProgressReview.compare(book, remote, local)
    private val actions = mutableListOf<ProgressIntent>()
    private fun node(id: Int) = rule.onNodeWithText(rule.activity.getString(id))

    @Test
    fun `上传前可核对远端版本号，取消后不写入，再确认只提交展示的基线`() {
        rule.setContent { AppPreview { LibraryProgressScreen(ProgressState(review)) { actions.add(it) } } }
        node(R.string.library_progress_upload).performScrollTo().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.library_progress_replace, 4)).assertIsDisplayed()
        node(CommonR.string.cancel).performClick()
        rule.runOnIdle { assertTrue(actions.isEmpty()) }
        node(R.string.library_progress_upload).performScrollTo().performClick()
        node(R.string.library_progress_confirm).performClick()
        rule.runOnIdle { assertEquals(ProgressIntent.Confirm(ProgressAction.UPLOAD, review), actions.single()) }
    }

    @Test
    fun `切换读者时关闭恢复确认并清除两端进度`() {
        var state by mutableStateOf(ProgressState(review))
        rule.setContent { AppPreview { LibraryProgressScreen(state) { actions.add(it) } } }
        node(R.string.library_progress_read).performScrollTo().performClick()
        node(R.string.library_progress_confirm).assertIsDisplayed()
        rule.runOnIdle { state = ProgressState() }
        node(R.string.library_progress_confirm).assertDoesNotExist()
        node(R.string.library_progress_here).assertDoesNotExist()
        node(R.string.library_progress_there).assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `旧条目可验证原件但不能上传进度，不支持的定位对象也隐藏覆盖操作`() {
        var state by mutableStateOf(ProgressState(ProgressReview.compare(book, remote, null)))
        rule.setContent { AppPreview { LibraryProgressScreen(state) { actions.add(it) } } }
        node(R.string.library_progress_upload).assertDoesNotExist()
        node(R.string.library_progress_verify).performScrollTo().performClick()
        node(R.string.library_progress_confirm).assertIsDisplayed()
        rule.runOnIdle {
            val unknown = remote.copy(locator = buildJsonObject { put("kind", JsonPrimitive("different")) })
            state = ProgressState(ProgressReview.compare(book, unknown, local))
        }
        node(R.string.library_progress_bad_remote).performScrollTo().assertIsDisplayed()
        node(R.string.library_progress_upload).assertDoesNotExist()
        node(R.string.library_progress_read).assertDoesNotExist()
        node(R.string.library_progress_confirm).assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }
}
