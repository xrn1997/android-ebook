package com.ebook.book.detail

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.common.ui.preview.AppPreview
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class BookDetailScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `首读失败可重试 加载中禁用操作 空目录禁读 入架后才能校准`() {
        val book = BookShelfEntity(noteUrl = "book", bookInfo = BookInfoEntity(name = "样书"))
        var state by mutableStateOf(BookDetailUiState(loading = false, loadError = true))
        compose.setContent {
            AppPreview {
                BookDetailScreen(
                    state = state, onReadClick = {}, onShelfClick = {}, onEditMetaClick = {},
                    onRetry = { state = BookDetailUiState(bookShelf = book) },
                )
            }
        }
        fun action(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        action(CommonR.string.retry).performClick()
        action(R.string.add_to_shelf).assertIsNotEnabled()

        compose.runOnIdle { state = state.copy(loading = false) }
        action(R.string.read).assertIsNotEnabled()
        action(R.string.edit_book_meta_title).assertDoesNotExist()

        compose.runOnIdle {
            state = state.copy(bookShelf = book.copy(entryId = "saved", chapterList = listOf(ChapterListEntity())))
        }
        action(R.string.continue_read).assertIsEnabled()
        action(R.string.edit_book_meta_title).assertExists()
    }
}
