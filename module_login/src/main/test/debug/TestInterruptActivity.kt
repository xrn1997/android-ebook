package debug

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.ebook.common.event.KeyCode
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseComposeActivity

/** 登录模块独立运行时验证拦截与参数传递。 */
@Route(path = KeyCode.Login.TEST_INTERRUPT_PATH, params = ["needLogin", "true"])
class TestInterruptActivity : BaseComposeActivity() {
    @Composable
    override fun PageContent() {
        val message = intent.getStringExtra("msg").orEmpty()
        val key = intent.getIntExtra("key", -1)
        val flag = intent.getBundleExtra("bundle2")?.getBoolean("123")
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("$message $key $flag")
        }
    }
}
