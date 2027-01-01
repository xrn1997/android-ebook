package com.ebook.common

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ebook.common.domain.SessionExpiry
import com.ebook.common.event.KeyCode
import com.therouter.TheRouter
import com.xrn1997.common.mvi.compose.BaseComposeActivity
import com.xrn1997.common.util.ToastUtil
import kotlinx.coroutines.launch

/** 只让前台业务页领取提示。无页面时保留，分屏或重建时也只领取一次。 */
internal class SessionExpiryAlerts(private val sessions: () -> SessionExpiry) : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity !is BaseComposeActivity) return
        activity.observeSessionExpiry(sessions) { notice ->
            when (notice) {
                is SessionExpiry.Notice.CredentialsNotSaved ->
                    ToastUtil.showShort(activity, activity.getString(R.string.session_not_saved))
                is SessionExpiry.Notice.Expired -> {
                    ToastUtil.showShort(activity, activity.getString(R.string.session_expired))
                    val intent = TheRouter.build(KeyCode.Login.LOGIN_PATH).createIntent(activity)
                    val target = intent.component
                    if (target != null && target.className != activity.javaClass.name) {
                        activity.startActivity(intent)
                    }
                }
            }
        }
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

internal fun ComponentActivity.observeSessionExpiry(sessions: () -> SessionExpiry, show: (SessionExpiry.Notice) -> Unit) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val expiry = sessions()
            expiry.pending.collect { notice ->
                if (notice != null && !isFinishing && expiry.consume(notice)) show(notice)
            }
        }
    }
}
