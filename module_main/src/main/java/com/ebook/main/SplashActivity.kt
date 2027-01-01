package com.ebook.main

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.withStarted
import coil.compose.AsyncImage
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.store.ReaderResumeStore
import com.therouter.TheRouter
import com.xrn1997.common.ui.theme.AppTheme
import com.xrn1997.common.util.Logger
import com.xrn1997.common.util.setStatusBarColor
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@SuppressLint("CustomSplashScreen")
@AndroidEntryPoint
class SplashActivity : ComponentActivity() {
    @Inject
    lateinit var shelf: Lazy<ShelfRepository>

    private var navigated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // 欢迎图覆盖到状态栏后，图标统一用浅色保证可读
        setStatusBarColor(isLight = false)

        // 旋转重建且此前已跳转主页，避免叠开第二个 MainActivity
        if (savedInstanceState?.getBoolean(KEY_NAVIGATED, false) == true) {
            finish()
            return
        }

        setContent {
            AppTheme.Content { SplashScreen(::openHome) }
        }
    }

    private suspend fun openHome() {
        val marker = ReaderResumeStore.pending()
        val restore = marker?.takeIf { entry ->
            try {
                withContext(Dispatchers.IO) { shelf.get().getBookByUrl(entry.noteUrl)?.entryId == entry.entryId }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Logger.w(TAG, "读取上次阅读条目失败")
                false
            }
        }
        lifecycle.withStarted {
            if (isFinishing || navigated) return@withStarted
            navigated = true
            // 主页垫底，未装配阅读器或路由尚未就绪时也有可用落点。
            startActivity(Intent(this, MainActivity::class.java))
            if (marker != null && (restore == null || !startReaderActivity(marker))) {
                ReaderResumeStore.clear(marker)
            }
            finish()
        }
    }

    private fun startReaderActivity(entry: ReaderResumeStore.Entry): Boolean {
        val route = TheRouter.build(KeyCode.Book.READ_PATH).withString(RouteArgs.ENTRY_ID, entry.entryId)
        if (entry.noteUrl.length <= RouteArgs.MAX_LOCATOR_CHARS) {
            route.withString(RouteArgs.RESUME_NOTE_URL, entry.noteUrl)
        }
        val intent = route.createIntent(this)
        if (intent.component == null) {
            Logger.d(TAG, "阅读器路由未落地：${KeyCode.Book.READ_PATH}")
            return false
        }
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Logger.e(TAG, "阅读器路由落地页不可启动：${KeyCode.Book.READ_PATH}", e)
            false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_NAVIGATED, navigated)
    }

    companion object {
        private val TAG: String = SplashActivity::class.java.simpleName
        private const val KEY_NAVIGATED = "key_navigated"
    }
}

private const val SPLASH_MS = 3000L

private fun remainingTime(deadline: Long): Long =
    (deadline - SystemClock.elapsedRealtime()).takeIf { it in 1..SPLASH_MS } ?: 0L

@Composable
internal fun SplashScreen(onContinue: suspend () -> Unit) {
    var deadline by rememberSaveable { mutableLongStateOf(SystemClock.elapsedRealtime() + SPLASH_MS) }
    var remainingMs by remember { mutableLongStateOf(remainingTime(deadline)) }
    LaunchedEffect(Unit) {
        while (remainingMs > 0L) {
            delay(minOf(50L, remainingMs))
            remainingMs = remainingTime(deadline)
        }
        onContinue()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AsyncImage(
            model = R.drawable.welcome,
            contentDescription = stringResource(R.string.start_background),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        Button(
            onClick = { deadline = 0L },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 32.dp, bottom = 64.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.6f),
                contentColor = MaterialTheme.colorScheme.inverseOnSurface
            )
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val seconds by remember { derivedStateOf { ((remainingMs + 999) / 1000).toInt() } }
                Text(
                    text = stringResource(R.string.skip_countdown, seconds),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { remainingMs / SPLASH_MS.toFloat() },
                    modifier = Modifier
                        .width(56.dp)
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.3f)
                )
            }
        }
    }
}
