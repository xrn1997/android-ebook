package com.ebook.me.repository

import android.content.Context
import androidx.core.content.edit
import com.ebook.me.util.AppVersion
import com.xrn1997.common.util.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/** 只保存成功检查的时间和标签。升级安装后按新版本重新判断角标。 */
@Singleton
class ReleaseStateStore internal constructor(
    private val context: Context,
    private val clock: Clock,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, Clock.systemUTC())

    private val prefs = context.getSharedPreferences("release_state", Context.MODE_PRIVATE)

    val currentVersionName: String? by lazy {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            Logger.w("ReleaseStateStore", "读取本地版本失败", e)
            null
        }
    }
    private val currentVersion by lazy { currentVersionName?.let(AppVersion::parse) }

    internal val hasUpdateAvailable: Boolean
        get() = hasUpdate(prefs.getString(KEY_TAG, null)?.let(AppVersion::parse)) == true

    internal fun shouldAutoRefresh(): Boolean {
        val last = prefs.getLong(KEY_SUCCESS_TIME, 0L)
        return last == 0L || clock.millis() - last >= REFRESH_INTERVAL_MS
    }

    /** 无法比较时保留上次结论和下一次静默检查机会。 */
    internal fun recordConclusion(result: ReleaseCheckResult): Boolean? {
        val update = hasUpdate(result.version) ?: return null
        prefs.edit {
            putString(KEY_TAG, result.remoteTag)
            putLong(KEY_SUCCESS_TIME, clock.millis())
        }
        return update
    }

    private fun hasUpdate(remote: AppVersion?): Boolean? {
        val current = currentVersion ?: return null
        return remote?.let { current < it }
    }

    private companion object {
        const val KEY_TAG = "last_checked_tag"
        const val KEY_SUCCESS_TIME = "last_success_check_time"
        val REFRESH_INTERVAL_MS = Duration.ofDays(7).toMillis()
    }
}
