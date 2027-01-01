package com.ebook.me.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.ebook.api.auth.SessionVersion
import com.ebook.common.R as CommonR
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.ThemeMode
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommentFeedState
import com.ebook.common.ui.preview.AppPreview
import com.ebook.me.R
import com.ebook.me.mvvm.viewmodel.CacheManageViewModel
import com.ebook.me.mvvm.viewmodel.MeUiState
import com.ebook.me.mvvm.viewmodel.ProfileDisplayState
import com.ebook.me.mvvm.viewmodel.ReadingStats
import com.ebook.me.mvvm.viewmodel.ServerAddressUi
import com.ebook.me.mvvm.viewmodel.SettingUiState
import com.ebook.me.page.MainMeScreen
import com.ebook.me.repository.CacheType
import com.ebook.me.view.CacheManageScreen
import com.ebook.me.view.ModifyInformationScreen
import com.ebook.me.view.ModifyNicknameScreen
import com.ebook.me.view.MyCommentScreen
import com.ebook.me.view.SettingScreen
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
class MeScreensRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = ui.onNodeWithText(ui.activity.getString(id))

    @Test
    fun `无昵称仍显示为已登录 退出后清除身份并可重新登录`() {
        val user = mutableStateOf(MeUiState(isLoggedIn = true, username = "reader@example.com", userId = 1042))
        var logins = 0
        ui.setContent {
            AppPreview {
                MainMeScreen(
                    uiState = user.value,
                    readingStats = ReadingStats(),
                    themeMode = ThemeMode.SYSTEM,
                    onLoginClick = { logins++ },
                    onMyCommentClick = {},
                    onMyInfoClick = {},
                    onSettingClick = {},
                )
            }
        }
        val uid = ui.onNodeWithText(ui.activity.getString(R.string.me_user_id, "1042"))
        uid.assertIsDisplayed()
        text(R.string.me_not_logged_in).assertDoesNotExist()
        text(R.string.me_login_now).assertDoesNotExist()

        user.value = MeUiState()
        uid.assertDoesNotExist()
        ui.onNodeWithText("reader@example.com", substring = true).assertDoesNotExist()
        text(R.string.me_login_now).performClick()
        assertEquals(1, logins)
    }

    @Test
    fun `小窗内仍能到达设置入口`() {
        var opened = 0
        ui.setContent {
            AppPreview {
                Box(Modifier.height(256.dp)) {
                    MainMeScreen(
                        MeUiState(), ReadingStats(), ThemeMode.SYSTEM,
                        onLoginClick = {}, onMyCommentClick = {}, onMyInfoClick = {},
                        onSettingClick = { opened++ },
                    )
                }
            }
        }
        val settings = text(R.string.setting_title)
        if (!settings.isDisplayed()) settings.performScrollTo()
        settings.assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    private fun settings(
        address: ServerAddressUi = ServerAddressUi(),
        onRestart: () -> Unit = {},
        onNavigate: (String) -> Unit = {},
    ) {
        ui.setContent {
            AppPreview {
                SettingScreen(
                    state = SettingUiState(sourcesCount = 2, session = SessionVersion(), serverAddressState = address),
                    appVersion = "1.0",
                    onIntent = {},
                    onNavigate = onNavigate,
                    onRestartApp = onRestart,
                    onOpenBookSource = null,
                )
            }
        }
    }

    @Test
    fun `设置页只显示服务器状态 点击进入地址页`() {
        val host = "reader.example"
        val routes = mutableListOf<String>()
        settings(ServerAddressUi(display = "https://$host:8443", isConfigured = true)) { routes += it }
        text(R.string.setting_server_address_status_custom).assertIsDisplayed()
        ui.onNodeWithText(host, substring = true).assertDoesNotExist()
        text(R.string.setting_server_address).performClick()
        assertEquals(listOf(KeyCode.Me.SERVER_ADDRESS_PATH), routes)
    }

    @Test
    fun `没有书源模块时隐藏管理入口 仍可查看服务器状态`() {
        settings()
        text(R.string.setting_server_address_status_unset).assertIsDisplayed()
        text(R.string.setting_book_source).assertDoesNotExist()
    }

    @Test
    fun `换址后从设置页确认重启`() {
        var restarts = 0
        settings(ServerAddressUi(pendingRestart = true), onRestart = { restarts++ })
        text(R.string.setting_server_address_restart_now).performClick()
        assertEquals(1, restarts)
    }

    @Test
    fun `修改密码只在登录模块可用时开放`() {
        val available = mutableStateOf(false)
        var opens = 0
        ui.setContent {
            AppPreview {
                Box(Modifier.height(144.dp)) {
                    ModifyInformationScreen(
                        profileState = ProfileDisplayState(nickname = "临渊客", avatarUrl = ""),
                        onModifyPhotoClick = {},
                        onModifyPasswordClick = { opens++ },
                        onModifyNicknameClick = {},
                        showPassword = available.value,
                    )
                }
            }
        }
        text(R.string.modify_password).assertDoesNotExist()
        available.value = true
        val password = text(R.string.modify_password)
        if (!password.isDisplayed()) password.performScrollTo()
        password.assertIsDisplayed().performClick()
        assertEquals(1, opens)
    }

    @Test
    fun `昵称拒绝纯空格并去掉提交值两端的空格`() {
        val submissions = mutableListOf<String>()
        ui.setContent { AppPreview { ModifyNicknameScreen("原昵称") { submissions += it } } }
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("   ")
        text(R.string.confirm_modify).assertIsNotEnabled()
        input.performTextReplacement("  新昵称  ")
        text(R.string.confirm_modify).performClick()
        assertEquals(listOf("新昵称"), submissions)
    }

    @Test
    fun `小窗口仍可重试我的评论，进入对应章节并在清空后显示空态`() {
        val comment = BookComment(
            id = 1, userId = 7, username = "甲", avatar = "",
            commentKey = "book#11", chapterName = "第十二章", bookName = "山海拾遗",
            content = "北望", addTime = "2026-09-30 16:04:21",
        )
        val state = mutableStateOf(CommentFeedState(loadError = "服务暂不可用\n".repeat(10)))
        val opened = mutableListOf<Long>()
        ui.setContent {
            AppPreview {
                Box(Modifier.height(200.dp)) {
                    MyCommentScreen(
                        state = state.value,
                        onCommentClick = { opened += it.id },
                        onDelete = {},
                        onRefresh = { state.value = CommentFeedState(list = listOf(comment)) },
                    )
                }
            }
        }
        text(R.string.my_comment_empty_title).assertDoesNotExist()
        val retry = text(CommonR.string.retry)
        if (!retry.isDisplayed()) retry.performScrollTo()
        retry.assertIsDisplayed().performClick()
        ui.onNodeWithText(requireNotNull(comment.chapterName)).performClick()
        assertEquals(listOf(comment.id), opened)
        state.value = CommentFeedState()
        text(R.string.my_comment_empty_title).assertIsDisplayed()
    }

    @Test
    fun `缓存管理页渲染出可清理总量与书籍占用两个口径`() {
        ui.setContent {
            AppPreview {
                CacheManageScreen(
                    uiState = CacheManageViewModel.CacheUiState(
                        items = listOf(
                            CacheManageViewModel.CacheItemState(CacheType.IMAGE, "12.8 MB"),
                            CacheManageViewModel.CacheItemState(CacheType.TEMP, "4.1 MB"),
                            CacheManageViewModel.CacheItemState(CacheType.OTHER, "1.5 MB"),
                        ),
                        totalText = "18.4 MB",
                        totalBytes = 19_294_208L,
                        booksSizeText = "142.6 MB",
                        bookCount = 12,
                    ),
                    detailState = null,
                    onOpenDetail = {},
                    onDismissDetail = {},
                    onClearCategory = {},
                    onClearAll = {},
                    canOpenShelf = true,
                    onOpenShelf = {},
                )
            }
        }

        ui.onNodeWithText("18.4 MB").assertIsDisplayed()
        ui.onNodeWithText("142.6 MB", substring = true).assertIsDisplayed()
    }
}
