package com.ebook.find.booksource

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ebook.common.ui.preview.AppPreview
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
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class BookSourceManageScreenRenderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun render(
        form: BookSourcePreviewForm,
        onConfirm: (List<ImportPreviewItem>) -> Unit = {},
    ): BookSourceViewModel.BookSourcePageState {
        val state = previewBookSourceState(form)
        composeRule.setContent {
            AppPreview {
                BookSourceManageScreen(
                    state = state,
                    onImportClick = {},
                    onExportAllClick = {},
                    onSetDefault = {},
                    onToggleEnabled = { _, _ -> },
                    onExportSource = {},
                    onDelete = {},
                    onConfirmImport = onConfirm,
                    onDismissPreview = {},
                )
            }
        }
        return state
    }

    @Test
    fun `清单显示两种书源，汇总只计入已启用条目`() {
        val state = render(BookSourcePreviewForm.MixedList)
        val enabled = state.sources.count { it.rule.enabled }
        val summary = composeRule.activity.getString(R.string.book_source_summary, state.sources.size, enabled)
        composeRule.onNodeWithText(summary).assertIsDisplayed()
        state.sources.forEach { composeRule.onNodeWithText(it.rule.name).assertIsDisplayed() }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.book_source_script_badge))
            .assertIsDisplayed()
    }

    @Test
    fun `空清单显示导入引导`() {
        render(BookSourcePreviewForm.NoSource)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.book_source_empty_title))
            .assertIsDisplayed()
    }

    @Test
    fun `导入按钮只计入有效项，确认时提交当前预览`() {
        var submitted: List<ImportPreviewItem>? = null
        val state = render(BookSourcePreviewForm.ImportPreview) { submitted = it }
        val confirm = composeRule.activity.getString(R.string.book_source_import_confirm, 2)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.book_source_will_overwrite_native))
            .assertIsDisplayed()
        composeRule.onNodeWithText(confirm).performClick()
        assertEquals(state.preview, submitted)
    }

    @Test
    fun `没有有效项时不能确认`() {
        render(BookSourcePreviewForm.ImportAllRejected)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.book_source_import_confirm, 0))
            .assertIsNotEnabled()
    }
}
