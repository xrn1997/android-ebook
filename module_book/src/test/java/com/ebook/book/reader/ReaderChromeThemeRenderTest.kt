package com.ebook.book.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.drawToBitmap
import com.ebook.book.R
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
class ReaderChromeThemeRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `恢复章节不可用时能打开目录，网络书也能选择换源`() {
        val local = mutableStateOf(false)
        var panel = ReaderPanel.NONE
        ui.setContent {
            ReaderResumeDialog(
                unavailable = true, isLocalBook = local.value, onPanel = { panel = it },
                onConfirm = { error("没有请求重试") }, onCancel = { error("没有请求退出") },
            )
        }
        fun action(id: Int) = ui.onNodeWithText(ui.activity.getString(id))
        action(R.string.switch_source).performClick()
        assertEquals(ReaderPanel.SOURCE_SWITCH, panel)
        ui.runOnIdle { local.value = true }
        action(R.string.switch_source).assertDoesNotExist()
        action(R.string.catalogue).performClick()
        assertEquals(ReaderPanel.CHAPTER, panel)
    }

    @Composable
    private fun ChromeBars(onSelect: (Int) -> Unit = {}) {
        Column(modifier = Modifier.fillMaxSize()) {
            ReaderTopBar(
                title = "第一章",
                subtitle = "测试书",
                isLocalBook = false,
                onBack = {},
                onDownload = {},
                onRefresh = {},
                onSwitchSource = {},
                onComment = {}
            )
            Spacer(modifier = Modifier.weight(1f))
            ReaderBottomBar(
                chapterAll = 12,
                sliderValue = 3f,
                activePanel = ReaderPanel.NONE,
                onChapterSelected = onSelect,
                onPrevChapter = {},
                onNextChapter = {},
                onCatalog = {},
                onLight = {},
                onFont = {},
                onSetting = {}
            )
        }
    }

    @Test
    fun `切换主题后顶栏和底栏都跟随界面配色`() {
        val light = lightColorScheme(surfaceContainer = Color(0xFF2E9BD6))
        val dark = darkColorScheme(surfaceContainer = Color(0xFF7B3FA0))
        val scheme = mutableStateOf(light)
        ui.setContent { MaterialTheme(colorScheme = scheme.value) { ChromeBars() } }

        for (palette in listOf(light, dark)) {
            scheme.value = palette
            ui.waitForIdle()
            // Robolectric 的暂停时钟不驱动 PixelCopy，直接绘制窗口。
            val image = ui.activity.window.decorView.drawToBitmap()
            val height = image.height / 4
            val pixels = IntArray(image.width * height)
            for (top in listOf(0, image.height - height)) {
                image.getPixels(pixels, 0, image.width, 0, top, image.width, height)
                assertTrue("栏背景未随主题更新，区域起点 $top", palette.surfaceContainer.toArgb() in pixels)
            }
        }
    }

    @Test
    fun `通过无障碍进度操作选章时按最近的章号跳转一次`() {
        val chapters = mutableListOf<Int>()
        ui.setContent { MaterialTheme { ChromeBars { chapters += it } } }
        val slider = ui.onNodeWithContentDescription(ui.activity.getString(R.string.reader_chapter_slider))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(7.2f) }
        assertEquals(listOf(6), chapters)
    }
}
