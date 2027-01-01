package com.ebook.book.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ebook.book.R
import com.ebook.common.R as CommonR
import com.ebook.book.comments.BookCommentsContent
import com.ebook.book.comments.BookCommentsIntent
import com.ebook.book.comments.BookCommentsState
import com.ebook.book.download.BookChapterSelectPage
import com.ebook.book.download.BookChapterSelection
import com.ebook.book.download.BookSelectionState
import com.ebook.book.download.DownloadBook
import com.ebook.book.download.DownloadBookGroup
import com.ebook.book.download.DownloadCenterContent
import com.ebook.book.download.DownloadCenterStep
import com.ebook.book.download.DownloadManageScreen
import com.ebook.book.reader.CandidateProgress
import com.ebook.book.reader.LightPanelContent
import com.ebook.book.reader.CandidateMatch
import com.ebook.book.reader.SourceSwitchCandidate
import com.ebook.book.reader.SourceSwitchSheetContent
import com.ebook.book.reader.SwitchFailureHint
import com.ebook.common.domain.BookComment
import com.ebook.common.ui.CommentFeedState
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.ui.preview.SAMPLE_CURRENT_USER_ID
import com.ebook.common.ui.preview.SAMPLE_OTHER_USER_ID
import com.ebook.common.ui.preview.sampleComment
import com.ebook.common.ui.preview.sampleComments
import com.ebook.common.ui.preview.sampleSearchBook
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.dao.ActiveDownload
import com.ebook.db.entity.DownloadChapterEntity
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class BookScreensRenderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun showComments(
        comments: List<BookComment>,
        userId: () -> Long = { SAMPLE_CURRENT_USER_ID },
        refresh: RefreshSnapshot = RefreshSnapshot(),
        draft: String? = "",
        onRetry: () -> Unit = {},
    ) {
        composeRule.setContent {
            AppPreview {
                val feed = CommentFeedState(list = comments, currentUserId = userId(), refresh = refresh)
                BookCommentsContent(BookCommentsState(feed, draft)) {
                    if (it == BookCommentsIntent.RetryLoadMore) onRetry()
                }
            }
        }
    }

    @Test
    fun `评论页保留输入栏，翻页失败可直接重试`() {
        val comments = sampleComments(2).map { it.copy(avatar = "") }
        var retried = false
        showComments(comments, refresh = RefreshSnapshot(loadMoreFailed = true)) { retried = true }
        comments.forEach { composeRule.onNodeWithText(it.username).assertIsDisplayed() }
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()

        val retry = composeRule.activity.getString(com.xrn1997.common.R.string.lib_common_load_failed_retry)
        composeRule.onNodeWithText(retry).performClick()
        assertTrue(retried)
    }

    @Test
    fun `仅本人可长按删除，切换账号后关闭原确认框`() {
        val comment = sampleComment(index = 1, userId = SAMPLE_CURRENT_USER_ID, avatar = "")
        var userId by mutableStateOf(SAMPLE_CURRENT_USER_ID)
        val guest = comment.copy(id = 2, userId = 0, content = "游客")
        showComments(listOf(comment, guest), userId = { userId })
        val row = composeRule.onNodeWithText(comment.content.orEmpty())
        row.performTouchInput { longClick() }
        composeRule.onNode(isDialog()).assertExists()
        userId = SAMPLE_OTHER_USER_ID
        composeRule.onNode(isDialog()).assertDoesNotExist()
        row.performTouchInput { longClick() }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        userId = 0
        composeRule.onNodeWithText("游客").performTouchInput { longClick() }
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `缺少评论归属时保留列表并隐藏输入栏`() {
        val comment = sampleComment(index = 1, avatar = "")
        showComments(listOf(comment), draft = null)
        composeRule.onNodeWithText(comment.content.orEmpty()).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun `下载中心按目录位置显示章号，点击暂停的书打开对应书目`() {
        val chapter = DownloadChapterEntity(durChapterIndex = 2, durChapterName = "雨")
        val active = DownloadBookGroup(
            entryId = "a", bookName = "甲", coverUrl = "",
            cachedChapters = 1, totalChapters = 6, remaining = 2, activeChapter = ActiveDownload(chapter, 2),
        )
        val paused = active.copy(entryId = "b", bookName = "乙", paused = true, activeChapter = null)
        var opened: String? = null
        composeRule.setContent {
            AppPreview {
                DownloadManageScreen(listOf(active, paused)) { opened = it.entryId }
            }
        }
        val label = composeRule.activity.getString(R.string.download_manage_downloading_chapter_format, 2, "雨")
        composeRule.onNodeWithText(label).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_manage_paused_tag)).assertIsDisplayed()
        composeRule.onNodeWithText(paused.bookName).performClick()
        assertEquals(paused.entryId, opened)
    }

    @Test
    fun `批次部分完成后暂停 主操作继续剩余任务且不强刷已完成章`() {
        var sheet by mutableStateOf(
            BookChapterSelection(
                book = DownloadBook("book", "source", "entry"), bookName = "样书", coverUrl = "",
                chapters = listOf(0, 2).map { ChapterListEntity(durChapterIndex = it, contentRef = "chapter-$it") },
                cachedIndices = emptySet(), queuedIndices = emptySet(), activeChapterIndex = null,
                initialSelected = setOf(0, 1),
            )
        )
        var resumes = 0
        val downloads = mutableListOf<Set<Int>>()
        composeRule.setContent {
            AppPreview {
                BookChapterSelectPage(
                    state = BookSelectionState.Ready(sheet),
                    onConfirm = { downloads += it },
                    onPauseBook = {},
                    onResumeBook = { resumes++ },
                    onCancelBook = {},
                    onRetry = {},
                )
            }
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_manage_download)).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(setOf(0, 1)), downloads)
            sheet = sheet.copy(cachedIndices = setOf(0), queuedIndices = setOf(2), paused = true)
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_manage_resume_book)).performClick()
        composeRule.runOnIdle {
            assertEquals(1, resumes)
            assertEquals(1, downloads.size)
        }
    }

    @Test
    fun `下载详情加载失败可重试，返回时区分列表与阅读器入口`() {
        var step by mutableStateOf<DownloadCenterStep>(DownloadCenterStep.Books)
        var direct by mutableStateOf(false)
        var exited = false
        var retried = false
        var sheet by mutableStateOf<BookSelectionState?>(null)
        composeRule.setContent {
            AppPreview {
                DownloadCenterContent(
                    step = step,
                    groups = emptyList(),
                    bookSheet = sheet,
                    isDirectFromReader = direct,
                    onBackToBooks = { step = DownloadCenterStep.Books },
                    onFinish = { exited = true },
                    onOpenBook = {},
                    onConfirmDownload = {},
                    onPauseBook = {},
                    onResumeBook = {},
                    onCancelBook = {},
                    onRetry = { retried = true },
                )
            }
        }
        step = DownloadCenterStep.PickBook
        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_center_loading))
            .assertIsDisplayed()
        sheet = BookSelectionState.Failed
        composeRule.onNodeWithText(composeRule.activity.getString(CommonR.string.retry)).performClick()
        assertTrue(retried)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle {
            assertEquals(DownloadCenterStep.Books, step)
            assertFalse(exited)
            direct = true
            step = DownloadCenterStep.PickBook
        }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertTrue(exited) }
    }

    @Test
    fun `小窗口关闭跟随系统后恢复手动亮度并显示百分比`() {
        var followSystem by mutableStateOf(true)
        var applied: Int? = null
        composeRule.setContent {
            AppPreview {
                Box(Modifier.height(144.dp)) {
                    LightPanelContent(
                        brightness = 128,
                        followSystem = followSystem,
                        onBrightnessChange = { applied = it },
                        onSystemBrightnessRestore = {},
                        onFollowSystemChange = { followSystem = it },
                    )
                }
            }
        }
        fun reach(text: String) = composeRule.onNodeWithText(text).apply {
            if (!isDisplayed()) performScrollTo()
            assertIsDisplayed()
        }
        reach(composeRule.activity.getString(R.string.brightness_auto))
        reach(composeRule.activity.getString(R.string.follow_system_brightness)).performClick()
        assertEquals(128, applied)
        reach(composeRule.activity.getString(R.string.reader_brightness_percent_format, 50))
    }

    private val candidates = listOf(
        SourceSwitchCandidate(sampleSearchBook(index = 1, name = "候选甲"), CandidateMatch.Exact),
        SourceSwitchCandidate(sampleSearchBook(index = 2, name = "候选乙"), CandidateMatch.SameTitle),
    )

    @Test
    fun `换源进行中那一行有反馈且整列表点不动`() {
        val firstBookName = candidates.first().book.name
        var pendingUrl by mutableStateOf<String?>(candidates.last().book.noteUrl)
        var switched: String? = null
        composeRule.setContent {
            AppPreview {
                SourceSwitchSheetContent(
                    bookName = "原书",
                    candidates = candidates,
                    progress = CandidateProgress(),
                    isSearching = false,
                    failureHint = null,
                    pendingUrl = pendingUrl,
                    onSwitch = { switched = it.noteUrl },
                )
            }
        }
        val applyingText = composeRule.activity.getString(R.string.source_switch_applying)
        composeRule.onNodeWithText(applyingText).assertIsDisplayed()

        composeRule.onNodeWithText(firstBookName).performClick()
        assertNull(switched)

        pendingUrl = null
        composeRule.waitForIdle()
        composeRule.onNodeWithText(applyingText).assertIsNotDisplayed()
        composeRule.onNodeWithText(firstBookName).performClick()
        assertEquals(candidates.first().book.noteUrl, switched)
    }

    @Test
    fun `换源四种失败各说一句且候选仍可用`() {
        var hint by mutableStateOf<SwitchFailureHint?>(null)
        composeRule.setContent {
            AppPreview {
                SourceSwitchSheetContent(
                    bookName = "原书",
                    candidates = candidates,
                    progress = CandidateProgress(),
                    isSearching = false,
                    failureHint = hint,
                    pendingUrl = null,
                    onSwitch = {},
                )
            }
        }
        val firstBookName = candidates.first().book.name
        val texts = mapOf(
            SwitchFailureHint.SourceInvalid to R.string.source_switch_target_invalid,
            SwitchFailureHint.AlreadyOnShelf to R.string.source_switch_target_on_shelf,
            SwitchFailureHint.Generic to R.string.source_switch_failed,
            SwitchFailureHint.SearchFailed to R.string.source_switch_search_failed,
        )
        texts.forEach { (kind, textRes) ->
            hint = kind
            composeRule.waitForIdle()
            composeRule.onNodeWithText(composeRule.activity.getString(textRes)).assertIsDisplayed()
            composeRule.onNodeWithText(firstBookName).assertIsDisplayed()
        }

        hint = null
        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.source_switch_failed))
            .assertIsNotDisplayed()
    }

    @Test
    fun `换源无候选时搜索中与搜完各说一句`() {
        var isSearching by mutableStateOf(true)
        composeRule.setContent {
            AppPreview {
                SourceSwitchSheetContent(
                    bookName = "原书",
                    candidates = emptyList(),
                    progress = CandidateProgress(),
                    isSearching = isSearching,
                    failureHint = null,
                    pendingUrl = null,
                    onSwitch = {},
                )
            }
        }
        val loading = composeRule.activity.getString(R.string.loading)
        val none = composeRule.activity.getString(R.string.source_switch_no_candidates)
        composeRule.onNodeWithText(loading).assertIsDisplayed()

        isSearching = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText(loading).assertIsNotDisplayed()
        composeRule.onNodeWithText(none).assertIsDisplayed()
    }
}
