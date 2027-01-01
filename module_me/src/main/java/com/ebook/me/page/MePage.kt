package com.ebook.me.page

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ebook.common.R as CommonR
import com.ebook.common.domain.ThemeMode
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.Avatar
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonListDivider
import com.ebook.common.ui.CommonListItem
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.preview.AppPreview
import com.ebook.me.R
import com.ebook.me.mvvm.viewmodel.MePageViewModel
import com.ebook.me.mvvm.viewmodel.MeUiState
import com.ebook.me.mvvm.viewmodel.ReadingStats
import com.therouter.TheRouter.build
import com.xrn1997.common.util.detectColor
import com.xrn1997.common.util.setStatusBarColor

@Composable
fun MePage(viewModel: MePageViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MainMeScreen(
        uiState = state.meState,
        readingStats = state.readingStats,
        themeMode = state.themeMode,
        onLoginClick = { build(KeyCode.Login.LOGIN_PATH).navigation(context) },
        onMyCommentClick = { build(KeyCode.Me.COMMENT_PATH).navigation(context) },
        onMyInfoClick = { build(KeyCode.Me.MODIFY_PATH).navigation(context) },
        onSettingClick = { build(KeyCode.Me.SETTING_PATH).navigation(context) }
    )
}

@Composable
fun MainMeScreen(
    uiState: MeUiState,
    readingStats: ReadingStats,
    themeMode: ThemeMode,
    onLoginClick: () -> Unit,
    onMyCommentClick: () -> Unit,
    onMyInfoClick: () -> Unit,
    onSettingClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            MeHeader(
                uiState = uiState,
                themeMode = themeMode,
                onEditClick = onMyInfoClick,
                onLoginClick = onLoginClick
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CommonUiTokens.pagePadding)
            ) {
                Spacer(modifier = Modifier.height(16.dp))
                ReadingStatsCard(readingStats = readingStats)
                Spacer(modifier = Modifier.height(CommonUiTokens.sectionSpacing))
                MeMenuCard(
                    onMyCommentClick = onMyCommentClick,
                    onSettingClick = onSettingClick
                )
            }
        }
    }
}

@Composable
private fun MeHeader(
    uiState: MeUiState,
    themeMode: ThemeMode,
    onEditClick: () -> Unit,
    onLoginClick: () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = MaterialTheme.colorScheme
    val gradientStart = if (darkTheme) colorScheme.primaryContainer else colorScheme.primary
    val gradientEnd = if (darkTheme) colorScheme.tertiaryContainer else colorScheme.tertiary
    val onGradient = if (darkTheme) colorScheme.onPrimaryContainer else colorScheme.onPrimary
    AdaptStatusBarIcons(gradientStart)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        gradientStart,
                        gradientEnd
                    )
                )
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = CommonUiTokens.pagePadding, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MeAvatar(
                isLoggedIn = uiState.isLoggedIn,
                avatarUrl = uiState.avatarUrl,
                ringColor = onGradient
            )
            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (uiState.isLoggedIn) {
                        uiState.nickname.ifBlank { stringResource(CommonR.string.not_set) }
                    } else {
                        stringResource(R.string.me_not_logged_in)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = onGradient,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when {
                    !uiState.isLoggedIn -> stringResource(R.string.me_login_hint)
                    uiState.username.isBlank() -> null
                    else -> stringResource(R.string.me_account_prefix, uiState.username)
                }
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = onGradient.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (uiState.isLoggedIn && uiState.userId > 0) {
                    Text(
                        text = stringResource(R.string.me_user_id, uiState.userId.toString()),
                        style = MaterialTheme.typography.bodySmall,
                        color = onGradient,
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // clip 放在 clickable 外层：默认涟漪按外接矩形绘制，不裁剪会露出方形阴影
            if (uiState.isLoggedIn) {
                Surface(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onEditClick),
                    shape = CircleShape,
                    color = onGradient.copy(alpha = 0.2f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.me_edit_profile_desc),
                            tint = onGradient,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                Surface(
                    modifier = Modifier
                        .clip(CommonUiTokens.pillShape)
                        .clickable(onClick = onLoginClick),
                    shape = CommonUiTokens.pillShape,
                    color = onGradient
                ) {
                    Text(
                        text = stringResource(R.string.me_login_now),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = gradientStart,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

// 头部渐变延伸至状态栏，离开当前 Tab 时恢复宿主图标颜色。
@Composable
private fun AdaptStatusBarIcons(gradientStart: Color) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity, gradientStart) {
        activity.setStatusBarColor(gradientStart.toArgb().detectColor())
        onDispose { activity.setStatusBarColor() }
    }
}

@Composable
private fun MeAvatar(isLoggedIn: Boolean, avatarUrl: String, ringColor: Color) {
    Box(
        modifier = Modifier.size(80.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = ringColor.copy(alpha = 0.25f)
        ) {}
        Avatar(
            url = if (isLoggedIn) avatarUrl else "",
            modifier = Modifier.size(72.dp),
            contentDescription = stringResource(R.string.me_avatar_desc),
        )
    }
}

@Composable
private fun ReadingStatsCard(readingStats: ReadingStats) {
    CommonCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatsColumn(
                value = readingStats.shelfCount.toString(),
                label = stringResource(R.string.me_shelf_count),
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(28.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            StatsColumn(
                value = readingStats.recentBookName ?: stringResource(R.string.me_recent_book_empty),
                label = stringResource(R.string.me_recent_book),
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp),
                isBookName = true
            )
        }
    }
}

@Composable
private fun StatsColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    isBookName: Boolean = false
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isBookName) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = value,
                style = if (isBookName) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun MeMenuCard(
    onMyCommentClick: () -> Unit,
    onSettingClick: () -> Unit
) {
    CommonCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            CommonListItem(
                icon = Icons.AutoMirrored.Outlined.Comment,
                title = stringResource(R.string.my_comment_title),
                iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = onMyCommentClick
            )
            CommonListDivider()
            CommonListItem(
                icon = Icons.Outlined.Settings,
                title = stringResource(R.string.setting_title),
                iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = onSettingClick
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun MainMeScreenLoggedInPreview() {
    AppPreview {
        MainMeScreen(
            uiState = MeUiState(
                isLoggedIn = true,
                nickname = "临渊客",
                username = "reader@example.com",
                avatarUrl = "https://avatar.sample.example.com/1.png",
            ),
            readingStats = ReadingStats(shelfCount = 12, recentBookName = "山海拾遗"),
            themeMode = ThemeMode.SYSTEM,
            onLoginClick = {},
            onMyCommentClick = {},
            onMyInfoClick = {},
            onSettingClick = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun MainMeScreenLoggedOutPreview() {
    AppPreview {
        MainMeScreen(
            uiState = MeUiState(),
            readingStats = ReadingStats(),
            themeMode = ThemeMode.LIGHT,
            onLoginClick = {},
            onMyCommentClick = {},
            onMyInfoClick = {},
            onSettingClick = {},
        )
    }
}
