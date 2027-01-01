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
import androidx.core.net.toUri
import com.ebook.common.R as CommonR
import com.ebook.api.auth.SessionVersion
import com.ebook.common.domain.ThemeMode
import com.ebook.common.event.KeyCode
import com.ebook.common.event.hasRoute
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
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import com.xrn1997.common.util.ToastUtil
import dagger.hilt.android.AndroidEntryPoint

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
        viewModel.dispatch(SettingIntent.RefreshSettings)
    }

    @Composable
    override fun PageContent(state: SettingUiState) {
        fun optionalRoute(path: String): (() -> Unit)? =
            if (hasRoute(path)) ({ TheRouter.build(path).navigation(this) }) else null

        SettingScreen(
            state = state,
            appVersion = viewModel.appVersionName,
            onIntent = viewModel::dispatch,
            onNavigate = { TheRouter.build(it).navigation(this) },
            onRestartApp = { restartApp(this) },
            onOpenBookSource = optionalRoute(KeyCode.Find.BOOK_SOURCE_PATH),
            onOpenSync = optionalRoute(KeyCode.Book.LIBRARY_SYNC_PATH),
        )
    }

    override suspend fun handleEffect(effect: SettingEffect) {
        when (effect) {
            is SettingEffect.ShowToast -> showToast(effect.text)
            SettingEffect.Finish -> finish()
        }
    }
}

@Composable
internal fun SettingScreen(
    state: SettingUiState,
    appVersion: String,
    onIntent: (SettingIntent) -> Unit,
    onNavigate: (String) -> Unit,
    onRestartApp: () -> Unit,
    onOpenBookSource: (() -> Unit)? = null,
    onOpenSync: (() -> Unit)? = null,
) {
    var showLogoutDialog by remember(state.session) { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CommonUiTokens.pagePadding)
        ) {
            SectionLabel(text = stringResource(R.string.setting_section_general))
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    ThemeSettings(state.themeMode) { onIntent(SettingIntent.SetThemeMode(it)) }
                    CommonListDivider()
                    LibrarySettings(
                        cacheSize = state.cacheSize,
                        sourcesCount = state.sourcesCount,
                        serverConfigured = state.serverAddressState.isConfigured,
                        onNavigate = onNavigate,
                        onOpenBookSource = onOpenBookSource,
                        onOpenSync = onOpenSync,
                    )
                }
            }

            Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))
            AboutSettings(
                appVersion = appVersion,
                hasUpdateAvailable = state.hasUpdateAvailable,
                onCheckUpdate = { onIntent(SettingIntent.CheckUpdate) },
                onOpenAbout = { onNavigate(KeyCode.Me.ABOUT_PATH) },
            )
            if (state.session != null) {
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

    UpdateDialog(state.updateState, appVersion) { onIntent(SettingIntent.ConsumeUpdateDialog) }
    if (showLogoutDialog && state.session != null) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.setting_logout)) },
            text = { Text(stringResource(R.string.setting_logout_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    onIntent(SettingIntent.Logout(state.session))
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
    if (state.serverAddressState.pendingRestart) {
        ServerAddressRestartDialog(onRestart = onRestartApp)
    }
}

@Composable
private fun ThemeSettings(themeMode: ThemeMode, onThemeSelected: (ThemeMode) -> Unit) {
    val isFollowingSystem = themeMode == ThemeMode.SYSTEM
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
            onThemeSelected(
                if (isFollowingSystem) ThemeMode.DARK else ThemeMode.SYSTEM
            )
        }
    )
    if (isFollowingSystem) return
    for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
        val light = mode == ThemeMode.LIGHT
        CommonListDivider()
        CommonListItem(
            icon = if (light) Icons.Outlined.WbSunny else Icons.Outlined.DarkMode,
            title = stringResource(if (light) R.string.setting_day_mode else R.string.setting_night_mode),
            trailingContent = {
                if (themeMode == mode) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            showArrow = false,
            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            onClick = { onThemeSelected(mode) },
        )
    }
}

@Composable
private fun LibrarySettings(
    cacheSize: String,
    sourcesCount: Int,
    serverConfigured: Boolean,
    onNavigate: (String) -> Unit,
    onOpenBookSource: (() -> Unit)?,
    onOpenSync: (() -> Unit)?,
) {
    CommonListItem(
        icon = Icons.Outlined.CleaningServices,
        title = stringResource(R.string.setting_clear_cache),
        trailingText = cacheSize.ifEmpty { stringResource(R.string.common_pending) },
        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        onClick = { onNavigate(KeyCode.Me.CACHE_PATH) }
    )
    if (onOpenBookSource != null) {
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
        onClick = { onNavigate(KeyCode.Me.LIBRARY_ACCESS_PATH) },
    )
    CommonListDivider()
    CommonListItem(
        icon = Icons.Outlined.Dns,
        title = stringResource(R.string.setting_server_address),
        trailingText = stringResource(
            if (serverConfigured) {
                R.string.setting_server_address_status_custom
            } else {
                R.string.setting_server_address_status_unset
            }
        ),
        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        onClick = { onNavigate(KeyCode.Me.SERVER_ADDRESS_PATH) }
    )
}

@Composable
private fun AboutSettings(
    appVersion: String,
    hasUpdateAvailable: Boolean,
    onCheckUpdate: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    SectionLabel(text = stringResource(R.string.setting_section_about))
    CommonCard(modifier = Modifier.fillMaxWidth()) {
        Column {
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
            CommonListItem(
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                title = stringResource(R.string.setting_about_us),
                iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = onOpenAbout
            )
        }
    }
}

@Composable
private fun UpdateDialog(updateState: UpdateState, appVersion: String, onDismissUpdateDialog: () -> Unit) {
    val context = LocalContext.current
    val updateOpenFailedText = stringResource(R.string.setting_check_update_open_failed)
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
            val remoteVersion = normalizeVersionTag(result.remoteTag)
            val downloadUrl = result.apkDownloadUrl
            AlertDialog(
                onDismissRequest = onDismissUpdateDialog,
                title = { Text(stringResource(R.string.setting_check_update_found_title, remoteVersion)) },
                text = {
                    Column {
                        Text(
                            result.body.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.setting_check_update_no_body)
                        )
                        if (downloadUrl == null) {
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
                                        data = downloadUrl.toUri()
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
}

@Preview(showBackground = true)
@Composable
private fun SettingScreenPreview() {
    SettingsPreview(SettingUiState(session = SessionVersion(), sourcesCount = 2, hasUpdateAvailable = true))
}

@PreviewLightDark
@Composable
private fun SettingScreenLoggedOutPreview() {
    SettingsPreview(SettingUiState(cacheSize = "18.4 MB", themeMode = ThemeMode.LIGHT))
}

@Composable
private fun SettingsPreview(state: SettingUiState) {
    AppPreview {
        SettingScreen(
            state = state,
            appVersion = "1.4.0",
            onIntent = {},
            onNavigate = {},
            onRestartApp = {},
            onOpenBookSource = {},
            onOpenSync = {},
        )
    }
}
