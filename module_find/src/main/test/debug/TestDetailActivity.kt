package debug

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.ebook.common.event.KeyCode
import com.ebook.common.event.searchBook
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseComposeActivity

/** 独立运行时接收转向本模块的详情路由。 */
@Route(path = KeyCode.Find.TEST_DETAIL_PATH)
class TestDetailActivity : BaseComposeActivity() {
    @Composable
    override fun PageContent() {
        val book = intent.searchBook() ?: return
        Column {
            Text(book.name)
            Text(book.author)
        }
    }
}
