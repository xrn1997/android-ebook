package com.ebook.me.view

import android.content.Intent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.ebook.common.R as CommonR
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.ThemeMode
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonListDivider
import com.ebook.common.ui.CommonListItem
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.InfoChip
import com.ebook.common.ui.SectionLabel
import com.ebook.common.ui.preview.AppPreview
import com.ebook.me.R
import com.ebook.me.mvvm.viewmodel.SettingEffect
import com.ebook.me.mvvm.viewmodel.SettingIntent
import com.ebook.me.mvvm.viewmodel.SettingUiState
import com.ebook.me.mvvm.viewmodel.SettingViewModel
import com.ebook.me.mvvm.viewmodel.UpdateState
import com.ebook.me.util.normalizeVersionTag
import com.therouter.TheRouter
import com.therouter.router.Route
import com.therouter.router.matchRouteMap
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.util.ToastUtil
import dagger.hilt.android.AndroidEntryPoint

/**
 * 设置页：通用（夜间模式 + 缓存管理 + 书源管理）+ 关于（版本检查更新/关于我们）+ 账号（退出登录）。
 *
 * 缓存管理与关于内容可公开访问，无需登录；退出登录受 [AndroidUserSessionManager.isLoggedIn] 条件守卫，
 * 未登录时自动隐藏整个账号区块。
 *
 * 交互设计（箭头语义：带箭头=点进去看，不带=当场执行的动作）：
 * - 「夜间模式跟随系统」为开关型条目（右侧 Switch，默认开）：开启时跟随系统深色状态；
 *   关闭后下方展开「日间模式 / 夜间模式」子菜单，选中项带勾选标记
 * - 「清除缓存」「书源管理」带箭头进各自的二级页（本页不直接执行清理，也不改书源清单；
 *   书源行的副标题是当前书源总数，来自 [com.ebook.me.mvvm.viewmodel.SettingUiState.sourcesCount]）
 * - 「版本」为动作型条目（点击触发真实更新检查，无箭头）：主动检查即时弹结果
 *   （检查中/已是最新/发现新版本可下载/检查失败）；进页时另有 7 天限频的静默刷新，
 *   有新版时版本号旁展示「新版」角标（不弹窗）
 * - 「关于我们」带箭头进关于页（用户协议/隐私政策/开源许可）
 * - 「退出登录」为动作型条目（点击弹确认，无箭头）
 * - 阅读背景主题在阅读器内设置，此页不做重复入口，避免两处状态源
 */
@AndroidEntryPoint
@Route(path = KeyCode.Me.SETTING_PATH)
class SettingActivity :
    BaseMviComposeActivity<SettingUiState, SettingIntent, SettingEffect, SettingViewModel>() {
    override val viewModel: SettingViewModel by viewModels()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.setting_title)
    }

    override fun onResume() {
        super.onResume()
        // 缓存管理页返回后：入口行大小要与实际清理结果同步
        viewModel.dispatch(SettingIntent.RefreshCacheSize)
        // 角标按「当前装机版本 vs 上次检查到的 tag」现场派生：用户可能装着新版本就回到本页，
        // 不重算会让「新版」一直挂着（VM 比页面活得久，构造时算一次不够）
        viewModel.dispatch(SettingIntent.RefreshUpdateBadge)
    }

    @Composable
    override fun PageContent(state: SettingUiState) {
        // 书源管理页住在 module_find：集成态有这条路由，module_me 独立运行时没有。
        // 不在独立态留一个点了没反应的入口（ADR-0026 的既有处置口径）。
        val showBookSource = remember {
            matchRouteMap(KeyCode.Find.BOOK_SOURCE_PATH) != null
        }

        SettingScreen(
            cacheSize = state.cacheSize,
            sourcesCount = state.sourcesCount,
            showBookSource = showBookSource,
            onOpenLibraryAccess = { TheRouter.build(KeyCode.Me.LIBRARY_ACCESS_PATH).navigation() },
            onOpenSync = if (remember { matchRouteMap(KeyCode.Book.LIBRARY_SYNC_PATH) != null }) {
                { TheRouter.build(KeyCode.Book.LIBRARY_SYNC_PATH).navigation() }
            } else null,
            // 版本号经 VM 转发：与「是否有新版」的比较基准同源（ReleaseStateStore）
            appVersion = viewModel.appVersionName,
            isLoggedIn = state.isLoggedIn,
            hasUpdateAvailable = state.hasUpdateAvailable,
            updateState = state.updateState,
            themeMode = state.themeMode,
            onCheckUpdate = {
                viewModel.dispatch(SettingIntent.CheckUpdate)
            },
            onDismissUpdateDialog = {
                viewModel.dispatch(SettingIntent.ConsumeUpdateDialog)
            },
            onOpenCacheManage = {
                TheRouter.build(KeyCode.Me.CACHE_PATH).navigation()
            },
            onOpenBookSource = {
                TheRouter.build(KeyCode.Find.BOOK_SOURCE_PATH).navigation()
            },
            onOpenAbout = {
                TheRouter.build(KeyCode.Me.ABOUT_PATH).navigation()
            },
            onThemeSelected = { mode ->
                viewModel.dispatch(SettingIntent.SetThemeMode(mode))
            },
            onLogout = {
                // 页面只发起。登出要先挂一个网络请求，收尾若放在本页作用域里，
                // 用户在请求回来前转屏就会把「清本地会话」一起取消掉；整条链改由 VM 跑完，
                // 提示与关页经副作用流下发
                viewModel.dispatch(SettingIntent.Logout)
            },
            isServerAddressConfigured = state.serverAddressState.isConfigured,
            isServerRestartPending = state.serverAddressState.pendingRestart,
            onOpenServerAddress = {
                TheRouter.build(KeyCode.Me.SERVER_ADDRESS_PATH).navigation()
            },
            onRestartApp = { restartApp(this) },
        )
    }

    override suspend fun handleEffect(effect: SettingEffect) {
        when (effect) {
            is SettingEffect.ShowToast -> showToast(effect.text)
            SettingEffect.Finish -> finish()
        }
    }
}

/**
 * 设置页内容：分组卡片 + 弹窗（检查更新/退出登录确认/重启提示）。
 *
 * 「服务器地址」行只显示状态（未配置/自定义）与入口，**不显示地址值**——服务器地址不是
 * 可以随便亮在锁屏/录屏里的东西；完整地址、明文警告与编辑都在服务器地址页（点进去再说）。
 *
 * @param isServerRestartPending 已改服务器地址、本进程尚未重启。它是**状态**而不是某次保存的回调：
 *   Activity 在 IO 写盘期间被重建（或页面被离开再回来），一次性回调会丢，强制重启就被绕过了；
 *   本参数为 true 时无条件渲染不可取消的重启提示（服务器地址页同样按此状态渲染，
 *   两处都是为了「转屏/离页后仍要弹」）。
 * @param showBookSource false 时整行隐藏书源入口——module_me 独立运行没有 module_find 的路由，
 *   不能留一个点了没反应的入口。
 */
@Composable
fun SettingScreen(
    cacheSize: String,
    sourcesCount: Int,
    appVersion: String,
    isLoggedIn: Boolean,
    hasUpdateAvailable: Boolean,
    updateState: UpdateState,
    themeMode: ThemeMode,
    onCheckUpdate: () -> Unit,
    onDismissUpdateDialog: () -> Unit,
    onOpenCacheManage: () -> Unit,
    onOpenBookSource: () -> Unit,
    onOpenAbout: () -> Unit,
    onThemeSelected: (ThemeMode) -> Unit,
    onLogout: () -> Unit,
    isServerAddressConfigured: Boolean,
    onOpenServerAddress: () -> Unit,
    onRestartApp: () -> Unit,
    isServerRestartPending: Boolean,
    showBookSource: Boolean = true,
    onOpenSync: (() -> Unit)? = null,
    onOpenLibraryAccess: () -> Unit = {},
) {
    var showLogoutDialog by remember { mutableStateOf(false) }
    // 跟随系统 = 当前模式为 SYSTEM；关闭后展开日间/夜间子菜单
    val isFollowingSystem = themeMode == ThemeMode.SYSTEM
    // 缓存大小空串 = 计算中，占位文案经资源解析（VM 不持有用户可见文本）
    val cacheSizeDisplay = cacheSize.ifEmpty { stringResource(R.string.common_pending) }
    val context = LocalContext.current
    // 「下载」跳系统浏览器/下载器失败时的提示（供按钮 onClick 这种非 @Composable 上下文取用）；
    // 刻意不复用 setting_check_update_error：那是「检查」失败的文案，检查此时已成功
    val updateOpenFailedText = stringResource(R.string.setting_check_update_open_failed)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // 页面左右留白取统一令牌（唯一事实源），不在页内写同语义的 16dp 字面值
                .padding(horizontal = CommonUiTokens.pagePadding)
        ) {
            SectionLabel(text = stringResource(R.string.setting_section_general))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    // 夜间模式跟随系统：开关型条目，右侧 Switch；开启=SYSTEM，关闭后下方展开日间/夜间子菜单
                    CommonListItem(
                        icon = Icons.Outlined.DarkMode,
                        title = stringResource(R.string.setting_follow_system),
                        trailingContent = {
                            Switch(
                                checked = isFollowingSystem,
                                onCheckedChange = { followSystem ->
                                    onThemeSelected(
                                        if (followSystem) ThemeMode.SYSTEM else ThemeMode.DARK
                                    )
                                }
                            )
                        },
                        showArrow = false,
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onClick = {
                            // 点击整行也切换开关（与 Switch 行为一致）
                            onThemeSelected(
                                if (isFollowingSystem) ThemeMode.DARK else ThemeMode.SYSTEM
                            )
                        }
                    )
                    // 关闭跟随系统后展开日间/夜间子菜单，选中项带勾选标记
                    if (!isFollowingSystem) {
                        CommonListDivider()
                        CommonListItem(
                            icon = Icons.Outlined.WbSunny,
                            title = stringResource(R.string.setting_day_mode),
                            trailingContent = {
                                if (themeMode == ThemeMode.LIGHT) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            showArrow = false,
                            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = { onThemeSelected(ThemeMode.LIGHT) }
                        )
                        CommonListDivider()
                        CommonListItem(
                            icon = Icons.Outlined.DarkMode,
                            title = stringResource(R.string.setting_night_mode),
                            trailingContent = {
                                if (themeMode == ThemeMode.DARK) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            showArrow = false,
                            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = { onThemeSelected(ThemeMode.DARK) }
                        )
                    }
                    CommonListDivider()
                    CommonListItem(
                        icon = Icons.Outlined.CleaningServices,
                        title = stringResource(R.string.setting_clear_cache),
                        trailingText = cacheSizeDisplay,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onOpenCacheManage
                    )
                    // 书源管理：导航型条目（进书源页做导入/启用/删除），副标题给当前书源数。
                    // 独立运行时 module_find 不在依赖图里、路由不存在，整行不渲染——
                    // 留一个点了没反应的入口比不给更糟（ADR-0026）。
                    if (showBookSource) {
                        CommonListDivider()
                        CommonListItem(
                            icon = Icons.Outlined.Source,
                            title = stringResource(R.string.setting_book_source),
                            trailingText = stringResource(R.string.setting_book_source_count, sourcesCount),
                            iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            onClick = onOpenBookSource
                        )
                    }
                    CommonListDivider()
                    if (onOpenSync != null) {
                        CommonListItem(
                            icon = Icons.Outlined.CloudSync,
                            title = stringResource(R.string.setting_library_sync),
                            iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onOpenSync,
                        )
                        CommonListDivider()
                    }
                    CommonListItem(
                        icon = Icons.Outlined.VpnKey,
                        title = stringResource(R.string.library_access_title),
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onOpenLibraryAccess,
                    )
                    CommonListDivider()
                    // 服务器地址：运行期覆盖后端基址，重启生效、换址清会话（ADR-0052）。
                    // 所有构建可见；mock 包下不影响假数据源。
                    // 行上只给「未配置/自定义」状态、不显示地址值：地址不是可以随便亮在
                    // 锁屏/录屏里的东西，完整值进服务器地址页看（带箭头=点进去，同缓存/书源行）。
                    CommonListItem(
                        icon = Icons.Outlined.Dns,
                        title = stringResource(R.string.setting_server_address),
                        trailingText = stringResource(
                            if (isServerAddressConfigured) {
                                R.string.setting_server_address_status_custom
                            } else {
                                R.string.setting_server_address_status_unset
                            }
                        ),
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onOpenServerAddress
                    )
                }
            }

            // 通用卡与关于卡之间的区块间距取统一令牌：跨 Tab 的卡片密度一致
            Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))

            SectionLabel(text = stringResource(R.string.setting_section_about))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    // 版本：动作型条目（点击触发检查更新），无箭头；有新版时版本号旁给「新版」角标
                    // CommonListItem 的 trailingContent 与 trailingText 互斥，故把版本号与角标一起放进 trailingContent
                    CommonListItem(
                        icon = Icons.Outlined.Info,
                        title = stringResource(R.string.setting_version),
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = appVersion,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (hasUpdateAvailable) {
                                    InfoChip(
                                        text = stringResource(R.string.setting_new_version_badge),
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                        },
                        showArrow = false,
                        iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onClick = onCheckUpdate
                    )
                    CommonListDivider()
                    // 关于我们：导航型条目（进关于页），带箭头
                    CommonListItem(
                        icon = Icons.AutoMirrored.Outlined.HelpOutline,
                        title = stringResource(R.string.setting_about_us),
                        iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        onClick = onOpenAbout
                    )
                }
            }

            // 未登录时隐藏账号区块（设置页无登录拦截，此处为唯一守卫）
            if (isLoggedIn) {
                // 关于卡与账号卡之间的区块间距，同上取统一令牌
                Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))

                SectionLabel(text = stringResource(R.string.setting_section_account))
                CommonCard(modifier = Modifier.fillMaxWidth()) {
                    CommonListItem(
                        icon = Icons.AutoMirrored.Outlined.Logout,
                        title = stringResource(R.string.setting_logout),
                        showArrow = false,
                        iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                        iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
                        onClick = { showLogoutDialog = true }
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    // 检查更新弹窗：按 updateState 语义分支渲染（不含 Idle——Idle 不展示弹窗）
    when (updateState) {
        UpdateState.Idle -> Unit
        UpdateState.Checking -> AlertDialog(
            onDismissRequest = onDismissUpdateDialog,
            title = { Text(stringResource(R.string.setting_check_update_title)) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.height(20.dp))
                    Text(stringResource(R.string.setting_check_update_checking))
                }
            },
            confirmButton = {}
        )
        UpdateState.UpToDate -> AlertDialog(
            onDismissRequest = onDismissUpdateDialog,
            title = { Text(stringResource(R.string.setting_check_update_title)) },
            text = { Text(stringResource(R.string.setting_check_update_message, appVersion)) },
            confirmButton = {
                TextButton(onClick = onDismissUpdateDialog) {
                    Text(stringResource(R.string.common_confirm))
                }
            }
        )
        is UpdateState.HasUpdate -> {
            val result = updateState.result
            // tag 形如 "V1.2.0"，资源里已自带 v 前缀，故先归一化再插值（否则渲染成 "vV1.2.0"）
            val remoteVersion = normalizeVersionTag(result.remoteTag)
            val downloadUrl = result.apkDownloadUrl
            AlertDialog(
                onDismissRequest = onDismissUpdateDialog,
                title = { Text(stringResource(R.string.setting_check_update_found_title, remoteVersion)) },
                text = {
                    Column {
                        // 发布说明是远端文本，直接展示（不做 Markdown 渲染），无说明时兜底
                        Text(
                            result.body.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.setting_check_update_no_body)
                        )
                        if (downloadUrl == null) {
                            // 该次发布没带 APK 附件：不摆一个点了只会关窗的假下载按钮
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.setting_check_update_no_apk),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    if (downloadUrl != null) {
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW).apply {
                                        data = android.net.Uri.parse(downloadUrl)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }.onFailure {
                                ToastUtil.showShort(context, updateOpenFailedText)
                            }
                            onDismissUpdateDialog()
                        }) {
                            Text(stringResource(R.string.setting_check_update_download))
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissUpdateDialog) {
                        // 无可下载附件时只剩一个关闭动作，用「确定」比「取消」贴切
                        Text(
                            stringResource(
                                if (downloadUrl != null) CommonR.string.cancel
                                else R.string.common_confirm
                            )
                        )
                    }
                }
            )
        }
        UpdateState.CheckError -> AlertDialog(
            onDismissRequest = onDismissUpdateDialog,
            title = { Text(stringResource(R.string.setting_check_update_title)) },
            text = { Text(stringResource(R.string.setting_check_update_error)) },
            confirmButton = {
                TextButton(onClick = onDismissUpdateDialog) {
                    Text(stringResource(R.string.common_confirm))
                }
            }
        )
    }

    // 退出登录二次确认：防止误触（清 token 不可逆，需重新登录）
    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.setting_logout)) },
            text = { Text(stringResource(R.string.setting_logout_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    onLogout()
                }) {
                    Text(stringResource(R.string.common_logout), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text(stringResource(CommonR.string.cancel))
                }
            }
        )
    }

    // 不可取消：旧地址下重新登录会把旧服务器的凭证带到新地址，没有「稍后」可言。
    // 编辑在服务器地址页；这里也按 pendingRestart 渲染同一枚提示——写盘在途的极小窗口里
    // 用户可能已返回本页，转屏/离页后回到设置同样要弹（两处同源状态，不是两套信号）
    if (isServerRestartPending) {
        ServerAddressRestartDialog(onRestart = onRestartApp)
    }
}

/**
 * 预览：设置页。
 *
 * `updateState` 传 [UpdateState.Idle]——其余分支（Checking/UpToDate/HasUpdate/CheckError）都会
 * 落一枚 `AlertDialog`，那是"点过检查更新之后"的形态，静态预览里默认不该弹出；
 * 而 `hasUpdateAvailable` 是「有新版」在列表项上的红点/文案表达，与弹窗无关，所以这里让它为 true，
 * 恰好把「派生态可见、但弹窗不抢屏」这一档单独拍下来。
 *
 * `cacheSize` 给空串：这一档走 `common_pending` 占位（计算中），是进页面第一眼看到的形态。
 */
@Preview(showBackground = true)
@Composable
private fun SettingScreenPreview() {
    AppPreview {
        SettingScreen(
            cacheSize = "",
            sourcesCount = 2,
            appVersion = "1.4.0",
            isLoggedIn = true,
            hasUpdateAvailable = true,
            updateState = UpdateState.Idle,
            themeMode = ThemeMode.SYSTEM,
            onCheckUpdate = {},
            onDismissUpdateDialog = {},
            onOpenCacheManage = {},
            onOpenBookSource = {},
            onOpenAbout = {},
            onThemeSelected = {},
            onLogout = {},
            isServerAddressConfigured = false,
            onOpenServerAddress = {},
            onRestartApp = {},
            isServerRestartPending = false,
        )
    }
}

/** 预览：未登录 + 缓存已算出。未登录时退出入口不该出现，算好的缓存大小走真实文案而非占位。 */
@PreviewLightDark
@Composable
private fun SettingScreenLoggedOutPreview() {
    AppPreview {
        SettingScreen(
            cacheSize = "18.4 MB",
            sourcesCount = 0,
            appVersion = "1.4.0",
            isLoggedIn = false,
            hasUpdateAvailable = false,
            updateState = UpdateState.Idle,
            themeMode = ThemeMode.LIGHT,
            onCheckUpdate = {},
            onDismissUpdateDialog = {},
            onOpenCacheManage = {},
            onOpenBookSource = {},
            onOpenAbout = {},
            onThemeSelected = {},
            onLogout = {},
            isServerAddressConfigured = false,
            onOpenServerAddress = {},
            onRestartApp = {},
            isServerRestartPending = false,
        )
    }
}
