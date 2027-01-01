package debug

import android.content.Intent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.lifecycleScope
import com.ebook.common.event.KeyCode
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseComposeActivity
import com.xrn1997.common.util.ToastUtil
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
@Route(path = KeyCode.Book.TEST_LOGIN_PATH)
class LoginActivity : BaseComposeActivity() {
    @Inject lateinit var login: MockLogin

    @Composable
    override fun PageContent() {
        Button(onClick = {
            loginOnNext()
        }) {
            Text("登录")
        }
    }

    private fun loginOnNext() {
        lifecycleScope.launch {
            if (!login.signIn()) {
                ToastUtil.showShort(this@LoginActivity, "模拟登录失败，请检查登录样本")
                return@launch
            }
            ToastUtil.showShort(this@LoginActivity, "登录成功")
            onBackPressedDispatcher.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}
