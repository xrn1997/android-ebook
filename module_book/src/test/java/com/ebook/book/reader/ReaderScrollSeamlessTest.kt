package com.ebook.book.reader

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ebook.db.event.DBCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 上下滚屏容器的**章界形态**回归：跨章是一条连续列表，不是一次「切章」。
 *
 * 验证跨章布局、加载占位和滚动锚点。短块让两章同时落进视口。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ReaderScrollSeamlessTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `本章末块之下直接接下一章标题与正文，且没有章界链接项`() {
        val book = FakeScrollBook(listOf(3, 2))
        val controller = newController(book)

        composeRule.setContent { ScrollBody(controller) }
        composeRule.waitForIdle()

        controller.setInitData(0, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
        composeRule.waitForIdle()

        // 两章的内容都在同一条列表里，且都画出来了
        listOf("第1章", "正文 0-0", "正文 0-2", "第2章", "正文 1-0", "正文 1-1").forEach {
            composeRule.onNodeWithText(it).assertIsDisplayed()
        }

        // 章界处只有标题分隔：下一章标题在本章末块之下、下一章首块又在标题之下
        val lastBlockBottom = composeRule.onNodeWithText("正文 0-2").getUnclippedBoundsInRoot().bottom
        val nextTitleTop = composeRule.onNodeWithText("第2章").getUnclippedBoundsInRoot().top
        val nextBlockTop = composeRule.onNodeWithText("正文 1-0").getUnclippedBoundsInRoot().top
        assertTrue(
            "下一章标题没有接在本章末块之下（末块底 $lastBlockBottom，标题顶 $nextTitleTop）",
            nextTitleTop >= lastBlockBottom,
        )
        assertTrue(
            "下一章首块没有接在它的标题之下（标题顶 $nextTitleTop，首块顶 $nextBlockTop）",
            nextBlockTop > nextTitleTop,
        )

        // 跨章已经由列表本身承担，章界链接项是多余的第二个入口
        composeRule.onAllNodes(hasText("下一章", substring = true)).assertCountEquals(0)
        composeRule.onAllNodes(hasText("上一章", substring = true)).assertCountEquals(0)
    }

    @Test
    fun `容器重新进入组合时不把进度写到列表首项那一章`() {
        val book = FakeScrollBook(listOf(3, 4, 5))
        val progress = mutableListOf<Pair<Int, Int>>()
        val controller = newController(book) { c, p -> progress += c to p }

        // 模拟「切到左右翻页再切回上下滚屏」：控制器仍持有上一次的章段，
        // 而容器是全新的 LazyListState，首帧 firstVisibleItemIndex 恒为 0——
        // 0 号项是最早物化那一章（章 0）的标题，照报就会把进度写成 (0, 0)
        controller.setInitData(1, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
        progress.clear()

        composeRule.setContent { ScrollBody(controller) }
        composeRule.waitForIdle()

        assertEquals("首次落点应用之前不回报滚动位置", 1, controller.anchorChapter)
        assertEquals(emptyList<Pair<Int, Int>>(), progress)
        composeRule.onNodeWithText("正文 1-0").assertIsDisplayed()
        assertEquals(1, controller.displayedPage()?.chapterIndex)
        controller.setInitData(1, 0)
        composeRule.waitForIdle()
        assertEquals("相同位置重新排版后仍能保存进度", 1, controller.displayedPage()?.chapterIndex)
    }

    @Test
    fun `按键滚到书末时上一块还露出一小段也应保存完整可见的末块`() {
        val controller = newController(FakeScrollBook(listOf(3)))
        controller.setInitData(0, 1)
        composeRule.setContent { ScrollBody(controller, blockHeightPx = 1300) }
        composeRule.waitForIdle()
        assertEquals(1, controller.displayedPage()?.durPageIndex)
        val last = composeRule.onNodeWithText("正文 0-2")
        val before = last.getUnclippedBoundsInRoot().top
        composeRule.runOnIdle { controller.turnNext() }
        composeRule.waitForIdle()
        assertTrue(last.assertIsDisplayed().getUnclippedBoundsInRoot().top < before)
        assertEquals(2, controller.displayedPage()?.durPageIndex)
        assertEquals(2, controller.anchorBlock)
    }

    @Test
    fun `单块末章的标题和正文同屏时按上一屏能回到前章`() {
        val edges = mutableListOf<ScrollEdge>()
        val controller = newController(FakeScrollBook(listOf(3, 1)), onScrollEdge = edges::add)
        controller.setInitData(1, 0)
        composeRule.setContent { ScrollBody(controller, blockHeightPx = 1300) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("第2章").assertIsDisplayed()
        composeRule.onNodeWithText("正文 1-0").assertIsDisplayed()
        assertEquals(1, controller.displayedPage()?.chapterIndex)
        composeRule.runOnIdle { controller.setInitData(1, 0) }
        composeRule.waitForIdle()
        assertEquals(1, controller.displayedPage()?.chapterIndex)
        composeRule.runOnIdle { controller.turnNext() }
        assertEquals(listOf(ScrollEdge.NoNextPage), edges)
        composeRule.runOnIdle { controller.turnPrev() }
        composeRule.waitForIdle()
        assertEquals(0, controller.displayedPage()?.chapterIndex)
        assertEquals(2, controller.displayedPage()?.durPageIndex)
    }

    @Test
    fun `手势在首项变化前打断按键动画，下一次按键不会跳过一块`() {
        val controller = newController(FakeScrollBook(listOf(6)))
        controller.setInitData(0, 1)
        composeRule.setContent { ScrollBody(controller, blockHeightPx = 1300) }
        composeRule.waitForIdle()
        assertEquals(1, controller.displayedPage()?.durPageIndex)

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnIdle { controller.turnNext() }
            repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
            assertEquals(2, controller.anchorBlock)
            composeRule.onNode(hasScrollAction()).performTouchInput {
                down(center)
                moveBy(Offset(0f, -64f))
                advanceEventTime(300)
                up()
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertEquals(1, controller.displayedPage()?.durPageIndex)
        assertEquals(1, controller.anchorBlock)
        composeRule.runOnIdle { controller.turnNext() }
        composeRule.waitForIdle()
        assertEquals(2, controller.displayedPage()?.durPageIndex)
    }

    @Test
    fun `跳转发出后才在上方展开的章节不能抢走落点`() {
        val book = FakeScrollBook(listOf(3, 4, 5))
        val gate = CompletableDeferred<Unit>()
        book.gates[ReaderPageKey(0, 0)] = gate
        val controller = newController(book)
        controller.setInitData(1, 0)
        gate.complete(Unit)
        assertEquals(3, controller.blockCountOf(0))
        composeRule.setContent { ScrollBody(controller, blockHeightPx = 1200) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("正文 1-0").assertIsDisplayed()
        assertEquals(1, controller.displayedPage()?.chapterIndex)
    }

    @Test
    fun `上方章节刷新为长章后保持当前屏且能跳回指定页`() {
        val sizes = mutableListOf(3, 30)
        val controller = newController(FakeScrollBook(sizes))
        composeRule.setContent { ScrollBody(controller) }
        controller.setInitData(1, 2)
        composeRule.waitForIdle()
        val current = composeRule.onNodeWithText("正文 1-2")
        val top = current.assertIsDisplayed().getUnclippedBoundsInRoot().top
        sizes[0] = 180
        controller.chapterRefreshed(0)
        composeRule.waitForIdle()
        assertEquals(180, controller.blockCountOf(0))
        assertEquals(top, current.assertIsDisplayed().getUnclippedBoundsInRoot().top)
        assertEquals(1, controller.anchorChapter)

        controller.setInitData(0, 150)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("正文 0-150").assertIsDisplayed()
    }

    @Test
    fun `块高未知时画加载占位而不是空白`() {
        val book = FakeScrollBook(listOf(3))
        val controller = newController(book)

        composeRule.setContent {
            // 排版还没落定时 还没有实测块高，容器不得因此把加载态压成 0 高
            ScrollBody(controller, blockHeightPx = 0)
        }
        composeRule.waitForIdle()

        controller.setInitData(0, DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第1章").assertIsDisplayed()
        composeRule.onNodeWithText("正文 0-0").assertIsDisplayed()
        val blockBounds = composeRule.onNodeWithText("正文 0-0").getUnclippedBoundsInRoot()
        val blockHeight = blockBounds.bottom - blockBounds.top
        assertTrue("块高未知时占位块塌成了 0 高（实际 $blockHeight）", blockHeight >= 1.dp)
    }

    private fun newController(
        book: FakeScrollBook,
        onScrollEdge: (ScrollEdge) -> Unit = {},
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ) = ReaderScrollController(
        scope = scope,
        chapterSize = { book.blocksPerChapter.size },
        chapterTitle = { "第${it + 1}章" },
        loadPage = { c, p -> book.load(c, p) },
        onProgress = onProgress,
        onScrollEdge = onScrollEdge,
    )

    @Composable
    private fun ScrollBody(controller: ReaderScrollController, blockHeightPx: Int = 200) {
        ReaderScroll(
            controller = controller,
            textColor = Color.Black,
            bgColor = Color.White,
            textSizeSp = 12f,
            lineHeight = 14.sp,
            blockHeightPx = blockHeightPx,
            canClickTurn = false,
            onCenterTap = {},
            onViewportSizeChanged = { _, _ -> },
        )
    }
}
