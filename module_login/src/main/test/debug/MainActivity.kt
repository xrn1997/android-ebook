package debug

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.event.KeyCode
import com.ebook.login.R
import com.therouter.TheRouter.build
import com.therouter.router.Route
import com.xrn1997.common.util.ToastUtil.showShort
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 接收登录成功后回到主页的路由，供单模块验证拦截与退出。 */
@AndroidEntryPoint
@Route(path = KeyCode.Main.MAIN_PATH)
class MainActivity : DebugHostActivity() {

    @Inject
    lateinit var userSessionManager: UserSessionManager

    @Composable
    override fun DebugHostContent() {
        DebugEntryScreen(
            onLogin = {
                if (userSessionManager.currentUser.value != null) {
                    showShort(this, "已经登录")
                } else {
                    build(KeyCode.Login.LOGIN_PATH).navigation()
                }
            },
            onRegister = { build(KeyCode.Login.REGISTER_PATH).navigation() },
            onInterrupt = {
                val bundle = Bundle()
                bundle.putBoolean("123", true)
                build(KeyCode.Login.TEST_INTERRUPT_PATH)
                    .withString("msg", "被therouter拦截的参数：")
                    .withInt("key", 1)
                    .withBundle("bundle2", bundle)
                    .navigation()
            },
            onExit = {
                lifecycleScope.launch {
                    if (userSessionManager.endSession()) showShort(this@MainActivity, "退出登录成功")
                }
            },
        )
    }
}

/** 调试入口按钮列表：复刻原 activity_main.xml 的四按钮布局（登录/注册/拦截/退出登录） */
@Composable
private fun DebugEntryScreen(
    onLogin: () -> Unit,
    onRegister: () -> Unit,
    onInterrupt: () -> Unit,
    onExit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Button(
            onClick = onLogin,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Text(text = stringResource(R.string.login))
        }

        Button(
            onClick = onRegister,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Text(text = stringResource(R.string.register))
        }

        Button(
            onClick = onInterrupt,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Text(text = stringResource(R.string.interrupt))
        }

        Button(
            onClick = onExit,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = stringResource(R.string.logout))
        }
    }
}
