package com.ebook.book.importer

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ebook.book.R
import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.ui.preview.AppPreview
import com.ebook.db.entity.ImportMatch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ImportBookScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `重复项再多也能查看最后一本和覆盖提示 只命中网络书时不提供补章`() {
        val matches = List(30) { ImportMatch("url-$it", "版本 $it", "甲", false, "id-$it") }
        val prompt = ImportDuplicateState.Detected(ParsedBookMeta("书", "甲"), matches)
        var decision: DuplicateResolution? = null
        ui.setContent { AppPreview { DuplicateDispositionDialog(prompt) { decision = it } } }

        fun text(id: Int) = ui.onNodeWithText(ui.activity.getString(id))
        text(R.string.import_duplicate_merge).assertDoesNotExist()
        ui.onNodeWithText("版本 29", substring = true).performScrollTo().assertIsDisplayed()
        text(R.string.import_duplicate_overwrite_desc).performScrollTo().assertIsDisplayed()
        text(R.string.import_duplicate_keep_both).performClick()
        ui.runOnIdle { assertEquals(DuplicateResolution.KEEP_BOTH, decision) }
    }

    @Test
    fun `关闭通知也能扫描 设置返回后按实际文件权限决定是否开始`() {
        val activity = ui.activity
        ShadowEnvironment.addExternalDir("books")
        shadowOf(activity.application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        fun filesAccess(mode: Int) {
            shadowOf(activity.getSystemService(AppOpsManager::class.java)).setMode(
                checkNotNull(AppOpsManager.permissionToOp(Manifest.permission.MANAGE_EXTERNAL_STORAGE)),
                activity.applicationInfo.uid,
                activity.packageName,
                mode,
            )
        }

        filesAccess(AppOpsManager.MODE_IGNORED)
        var scans = 0
        ui.setContent {
            AppPreview {
                ImportBookScreen(BookImportState()) { if (it == BookImportIntent.SearchLocalBooks) scans++ }
            }
        }
        fun tap(id: Int) = ui.onNodeWithText(activity.getString(id)).performClick()
        fun returnFromSettings(mode: Int) {
            tap(R.string.scan)
            tap(R.string.confirm)
            ui.runOnIdle {
                val intent = shadowOf(activity).nextStartedActivityForResult.intent
                assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, intent.action)
                filesAccess(mode)
                shadowOf(activity).receiveResult(intent, Activity.RESULT_CANCELED, Intent())
            }
        }

        tap(R.string.scan)
        tap(com.ebook.common.R.string.cancel)
        returnFromSettings(AppOpsManager.MODE_IGNORED)
        ui.runOnIdle { assertEquals(0, scans) }
        returnFromSettings(AppOpsManager.MODE_ALLOWED)
        ui.runOnIdle { assertEquals(1, scans) }
    }
}
