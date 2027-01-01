package com.ebook.find.view

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.ebook.common.ui.preview.AppPreview
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SearchBookItemTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `聚合结果显示来源和简介，加入书架不打开详情也不能重复加入`() {
        val book = SearchBookEntity(name = "书名", origin = "甲站", desc = "简介", lastChapter = "末章")
        val added = mutableStateOf(false)
        var opens = 0
        compose.setContent {
            AppPreview {
                SearchBookItem(
                    book, onItemClick = { opens++ }, onAddShelf = { added.value = true }, onShelf = added.value,
                )
            }
        }

        compose.onNodeWithText(book.origin).assertIsDisplayed()
        compose.onNodeWithText(book.desc).assertIsDisplayed()
        compose.onNodeWithText(book.lastChapter).assertDoesNotExist()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.add_to_shelf)).performClick()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.already_on_shelf)).assertIsNotEnabled()
        assertEquals(0, opens)
        compose.onNodeWithText(book.name).performClick()
        assertEquals(1, opens)
    }

    @Test
    fun `分类页隐藏书源，没有作者和简介时大字号仍能读到末章`() {
        val book = SearchBookEntity(name = "书名", origin = "甲站", lastChapter = "末章")
        compose.setContent {
            AppPreview {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                    SearchBookItem(book, onItemClick = {}, onAddShelf = {}, onShelf = false, showOrigin = false)
                }
            }
        }

        compose.onNodeWithText(book.origin).assertDoesNotExist()
        compose.onNodeWithText(book.lastChapter).assertIsDisplayed()
    }
}
