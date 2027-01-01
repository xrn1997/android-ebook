package debug

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.Avatar
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonListItem
import com.ebook.common.ui.preview.AppPreview
import com.ebook.me.R
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseComposeActivity
import com.xrn1997.common.util.ToastUtil
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
@Route(path = KeyCode.Me.TEST_LOGIN_PATH)
class LoginActivity : BaseComposeActivity() {
    @Inject lateinit var login: MockLogin
    @Inject lateinit var userSessionManager: UserSessionManager

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.me_test_login_title)
    }

    @Composable
    override fun PageContent() {
        TestLoginScreen(
            onLoginClick = { loginOnNext() },
            onLogoutClick = { logoutAndBack() }
        )
    }

    private fun loginOnNext() {
        lifecycleScope.launch {
            if (!login.signIn()) {
                ToastUtil.showShort(this@LoginActivity, "模拟登录失败，请检查登录样本")
                return@launch
            }
            ToastUtil.showShort(this@LoginActivity, getString(R.string.me_test_login_success))
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun logoutAndBack() {
        lifecycleScope.launch {
            userSessionManager.endSession()
            ToastUtil.showShort(this@LoginActivity, getString(R.string.me_test_logout_success))
            onBackPressedDispatcher.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}

@Composable
private fun TestLoginScreen(
    onLoginClick: () -> Unit,
    onLogoutClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // 独立运行说明：放在最前，先建立"这是调试页"的预期
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Science,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.me_test_mode_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 模拟用户卡片：头像 + 昵称/账号 + 一键登录
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // 模拟用户没有真头像：空串即由共享组件给出默认头像
                    Avatar(
                        url = "",
                        modifier = Modifier.size(72.dp),
                        contentDescription = stringResource(R.string.me_test_avatar_desc),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.me_test_user_nickname),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.me_test_user_account),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onLoginClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.me_test_login_button),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 辅助操作：一键退出，方便在已登录/未登录态之间切换验证
            CommonCard(modifier = Modifier.fillMaxWidth()) {
                CommonListItem(
                    icon = Icons.Outlined.Science,
                    title = stringResource(R.string.me_test_reset_login),
                    iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                    iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
                    showArrow = false,
                    onClick = onLogoutClick
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun TestLoginScreenPreview() {
    AppPreview {
        TestLoginScreen(
            onLoginClick = {},
            onLogoutClick = {},
        )
    }
}
