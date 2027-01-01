package com.ebook.find.booksource

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ebook.api.entity.ScriptSourceRule
import com.ebook.api.entity.SourceFormat
import com.ebook.api.library.LibrarySource
import com.ebook.api.library.libraryDialect
import com.ebook.api.library.ruleDigest
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.sampleScriptSource
import com.ebook.find.R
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
class SourceRevisionDialogsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val script = sampleScriptSource()
    private val old = LibrarySource(
        1, script.name, script.url, SourceFormat.SCRIPT.libraryDialect, 1, script.rawJson.ruleDigest(), script.rawJson,
    )
    private val head = old.copy(revision = 3, name = "现用书源", sha256 = "new", ruleJson = null)

    private fun node(id: Int, vararg args: Any) = rule.onNodeWithText(rule.activity.getString(id, *args))

    @Test
    fun `历史菜单只列较旧版本，选择后只请求预览`() {
        val events = mutableListOf<SourceSyncIntent>()
        rule.setContent { AppPreview { ServerSourceActions(head, true) { events.add(it) } } }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.source_sync_more, head.name)).performClick()
        node(R.string.source_sync_history).performClick()
        node(R.string.source_sync_history_preview, 3).assertDoesNotExist()
        node(R.string.source_sync_history_preview, 2).assertIsDisplayed()
        assertTrue(events.isEmpty())
        node(R.string.source_sync_history_preview, 1).performClick()
        rule.runOnIdle { assertEquals(SourceSyncIntent.PreviewRevision(head, 1), events.single()) }
    }

    @Test
    fun `历史原文默认收起，查看不触发写入，与现版相同则禁止恢复`() {
        val preview = ImportPreviewItem(
            format = SourceFormat.SCRIPT,
            scriptRule = ScriptSourceRule(bookSourceName = script.name, bookSourceUrl = script.url),
            scriptRawJson = script.rawJson,
            validation = ValidationResult.Valid,
        )
        var current by mutableStateOf(head)
        var confirmed = 0
        rule.setContent {
            AppPreview { RevisionPreview(SourceChange.Revision(current, old, preview), {}) { confirmed++ } }
        }
        node(R.string.source_sync_history_risk).assertIsDisplayed()
        rule.onNodeWithText(script.rawJson).assertDoesNotExist()
        node(R.string.source_sync_show_raw).performClick()
        rule.onNodeWithText(script.rawJson).assertExists()
        node(R.string.source_sync_hide_raw).performClick()
        rule.runOnIdle { assertEquals(0, confirmed) }
        node(R.string.source_sync_publish).performClick()
        rule.runOnIdle {
            assertEquals(1, confirmed)
            current = old.copy(revision = 4, ruleJson = null)
        }
        node(R.string.source_sync_publish).assertIsNotEnabled()
    }

    @Test
    fun `删除前明确范围和版本，按钮需单独确认`() {
        var confirmed = 0
        rule.setContent { AppPreview { DeleteSourceDialog(head, {}) { confirmed++ } } }
        node(R.string.source_sync_delete_hint, head.name, head.revision, head.tag).assertIsDisplayed()
        assertEquals(0, confirmed)
        node(R.string.source_sync_delete_all).performClick()
        rule.runOnIdle { assertEquals(1, confirmed) }
    }
}
