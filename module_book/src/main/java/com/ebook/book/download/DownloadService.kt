package com.ebook.book.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.xrn1997.common.util.Logger
import com.xrn1997.common.util.ToastUtil
import androidx.core.app.NotificationCompat
import com.ebook.book.R
import com.ebook.common.analyze.source.JsoupSourceReader
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.db.entity.DownloadChapterEntity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 队列持久化后才启动。服务处理前台生命周期和通知，命令串行化交给 DownloadCoordinator。 */
@AndroidEntryPoint
class DownloadService : Service() {
    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject lateinit var jsoupSourceReader: JsoupSourceReader
    @Inject lateinit var bookStore: BookStore
    @Inject lateinit var contentCache: ChapterContentCache

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var notifyManager: NotificationManager
    private var notification: Job? = null
    private var pausedWatcher: Job? = null
    private var foreground = false

    private val coordinator by lazy {
        val runner = DownloadRunner(
            hasChapter = { book, index, ref ->
                withContext(Dispatchers.IO) { bookStore.hasChapter(book, index, ref) }
            },
            readChapter = jsoupSourceReader::readChapter,
            isCurrent = downloadRepository::isCurrent,
            deleteTask = downloadRepository::deleteTask,
            invalidateBook = contentCache::invalidateBook,
        )
        val loop = DownloadBatchLoop(
            nextTask = downloadRepository::getNextDownloadTask,
            runChapter = runner::run,
            deleteOrphans = downloadRepository::deleteTasksOutsideShelf,
            countTasks = downloadRepository::countTasks,
            chapterIntervalMs = CHAPTER_INTERVAL_MS,
        )
        DownloadCoordinator(serviceScope, loop, downloadRepository::clearAllTasks, ::progress, ::finishBatch)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        serviceScope.cancel()
        downloadRepository.tryEmitState(DownloadState.Paused)
        postResult(R.string.offline_download, getString(R.string.notification_fgs_timeout_text))
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground) {
            notifyManager = getSystemService(NotificationManager::class.java)
            try {
                createNotificationChannels()
                startForeground(
                    ONGOING_NOTIFY_ID,
                    buildOngoingNotification(getString(R.string.notification_preparing), null, false),
                )
                foreground = true
            } catch (e: Exception) {
                Logger.e(TAG, "下载无法进入前台，队列已保留", e)
                downloadRepository.tryEmitState(DownloadState.Paused)
                postResult(R.string.offline_download, getString(R.string.download_start_restricted))
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        pausedWatcher?.cancel()
        pausedWatcher = null
        val command = when (intent?.action) {
            ACTION_PAUSE -> DownloadCommand.Pause
            ACTION_CANCEL -> DownloadCommand.Cancel
            else -> DownloadCommand.Start
        }
        coordinator.submit(startId, command)
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = null

    private fun progress(task: DownloadChapterEntity) {
        pausedWatcher?.cancel()
        pausedWatcher = null
        downloadRepository.tryEmitState(DownloadState.Progress(task))
        updateOngoingNotification(
            getString(R.string.notification_progress_format, task.bookName, task.durChapterName),
            paused = false,
        )
    }

    private fun finishBatch(result: DownloadResult) {
        notification?.cancel()
        pausedWatcher?.cancel()
        pausedWatcher = null
        val finished = result.end == BatchEnd.Finished
        if (result.end == BatchEnd.Interrupted) {
            updateOngoingNotification(getString(R.string.notification_paused_text), paused = true)
            watchPausedQueue(result.startId)
        } else if (!stopSelfResult(result.startId)) return
        downloadRepository.tryEmitState(if (finished) DownloadState.Finished else DownloadState.Paused)
        val message = when {
            result.retained > 0 && result.skipped > 0 ->
                getString(R.string.download_kept_format, result.retained, result.skipped)
            result.retained > 0 ->
                getString(R.string.download_kept_only_format, result.retained)
            result.skipped > 0 -> getString(R.string.download_finished_with_skipped_format, result.skipped)
            finished && result.worked -> getString(R.string.download_all_complete)
            else -> return
        }
        val title = if (finished && result.skipped + result.retained == 0) {
            R.string.notification_done_title
        } else {
            R.string.offline_download
        }
        postResult(title, message)
        ToastUtil.showShort(applicationContext, message)
    }

    /** 暂停期间用户在下载中心取消或删除全部书籍后，自动退出前台服务释放配额。 */
    private fun watchPausedQueue(startId: Int) {
        pausedWatcher = serviceScope.launch {
            downloadRepository.observeRemainingCount().first { it == 0 }
            if (downloadRepository.countTasks() == 0 && stopSelfResult(startId)) {
                downloadRepository.tryEmitState(DownloadState.Finished)
            }
        }
    }

    /**
     * 创建下载通知通道，并清理历史通道。
     *
     * 分两条：进行中/已暂停的常驻通知走 LOW（不弹横幅、不响铃，只占状态栏），
     * 完成通知走 DEFAULT（值得弹一次横幅）。通道重要性创建后就由系统/用户固化，
     * 改现有通道无效，所以新建后用新 id；旧通道 "40"（"App Service"）同步删除，
     * 否则用户通知设置里会留下重复且无用的项。
     */
    private fun createNotificationChannels() {
        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            getString(R.string.notification_channel_ongoing),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_ongoing_desc)
            setShowBadge(false)
        }
        val done = NotificationChannel(
            CHANNEL_DONE,
            getString(R.string.notification_channel_done),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.notification_channel_done_desc)
        }
        notifyManager.createNotificationChannels(listOf(ongoing, done))
        notifyManager.deleteNotificationChannel(LEGACY_CHANNEL)
    }

    /**
     * 构造常驻（进行中/已暂停）通知。
     *
     * [NotificationCompat.Builder.setOngoing] 是关键：原实现用不带 ongoing、还带 `setAutoCancel(true)` 的进度通知
     * 覆盖与 startForeground 同一 id 的常驻通知，等于把它降级成可划走的临时通知；
     * Android 13+ 本身就允许用户消除前台服务通知，一划掉后就再也看不到进度。
     * [NotificationCompat.Builder.setOnlyAlertOnce] 避免每章更新都响一次。动作按钮直接指向本服务的 Intent action，
     * 暂停/取消不必回到书架弹窗才能操作。
     */
    private fun buildOngoingNotification(
        contentText: String,
        remaining: Int?,
        paused: Boolean
    ): Notification {
        val actionTextRes = if (paused) R.string.notification_action_resume else R.string.notification_action_pause
        val actionName = if (paused) ACTION_RESUME else ACTION_PAUSE
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notification_download)
            .setContentTitle(getString(R.string.offline_download))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { remaining?.let {
                setSubText(getString(R.string.notification_remaining_format, it))
            } }
            .addAction(0, getString(actionTextRes), commandPendingIntent(actionName))
            .addAction(0, getString(R.string.notification_action_cancel), commandPendingIntent(ACTION_CANCEL))
            .setContentIntent(launcherPendingIntent())
            .build()
    }

    /**
     * 发送/更新常驻通知（尽力而为）。
     *
     * 通知不可用时（Android 13+ 未授予 POST_NOTIFICATIONS，或用户关了开关）直接跳过：
     * 此时 notify 会被系统静默丢弃，而前台服务本身不受影响——**下载不得因为通知发不出去而停摆**。
     * 查库与发送整体兜底，异常一律不回抛（调用链在同步下载循环上，见 [progress]）。
     */
    private fun updateOngoingNotification(contentText: String, paused: Boolean) {
        notification?.cancel()
        notification = serviceScope.launch {
            try {
                if (!notifyManager.areNotificationsEnabled()) {
                    Logger.d(TAG, "通知不可用，跳过下载通知更新")
                    return@launch
                }
                notifyManager.notify(
                    ONGOING_NOTIFY_ID,
                    buildOngoingNotification(contentText, downloadRepository.countTasks(), paused)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "下载通知更新失败（不影响下载流程）: ", e)
            }
        }
    }

    // 服务停止时常驻通知随之消失，结果与超时提示共用一条独立通知。
    private fun postResult(@StringRes title: Int, contentText: String) {
        try {
            if (!notifyManager.areNotificationsEnabled()) return
            val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_notification_download)
                .setContentTitle(getString(title))
                .setContentText(contentText)
                .setOngoing(false)
                .setAutoCancel(true)
                .setContentIntent(launcherPendingIntent())
                .build()
            notifyManager.notify(DONE_NOTIFY_ID, notification)
        } catch (e: Exception) {
            Logger.e(TAG, "下载通知发送失败", e)
        }
    }

    /**
     * 通知点击意图：跳 launcher 主页（= module_main 的 MainActivity）。
     *
     * module_book 不能依赖 module_main，故用 launcher Intent 间接跳转（原实现误用
     * Fragment::class.java 构造 Intent，PendingIntent.getActivity 点击即崩溃）；
     * launcher 解析失败返回 null，调用侧降级为无点击意图。下载管理页落地后应改为直达该页。
     */
    private fun launcherPendingIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(
                this, 0, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

    /**
     * 动作按钮意图：以 Intent action 直达 [onStartCommand]。
     *
     * 用 [PendingIntent.getForegroundService] 而非 getActivity：服务已被回收时也能先拉起再执行动作
     * （已存活时仅多一次 onStartCommand，各 action 分支均幂等）。
     * requestCode 按 action 区分，避免同 Intent 不的 PendingIntent 相互覆盖。
     */
    private fun commandPendingIntent(action: String): PendingIntent =
        PendingIntent.getForegroundService(
            this, action.hashCode(),
            Intent(this, DownloadService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        private val TAG: String = DownloadService::class.java.simpleName

        /** 章与章之间的间隔：降低对书源站点的请求压力 */
        private const val CHAPTER_INTERVAL_MS = 800L

        /** 常驻（进行中/已暂停）通知通道：LOW = 不弹横幅、不打扰 */
        private const val CHANNEL_ONGOING = "download_ongoing"

        /** 完成通知通道：DEFAULT = 允许弹一次横幅 */
        private const val CHANNEL_DONE = "download_done"

        /** 历史通道 id（原名 "App Service"）：重要性创建后改不动，故新建通道并删旧的 */
        private const val LEGACY_CHANNEL = "40"

        /** 常驻通知 id：必须与 [startForeground] 用同一 id，否则前台服务通知与进度通知会共存两条 */
        private const val ONGOING_NOTIFY_ID = 19931118

        /** 完成通知 id：与常驻分离，服务销毁后仍留在通知栏 */
        private const val DONE_NOTIFY_ID = 19931119

        /** Intent action：暂停当前下载批次（保留任务） */
        const val ACTION_PAUSE = "com.ebook.book.action.PAUSE_DOWNLOAD"

        /** Intent action：继续下载库中未完成任务 */
        const val ACTION_RESUME = "com.ebook.book.action.RESUME_DOWNLOAD"

        /** Intent action：清空队列并取消下载 */
        const val ACTION_CANCEL = "com.ebook.book.action.CANCEL_DOWNLOAD"

        /**
         * 以前台服务方式启动本服务，并把系统"不允许启动"收口成返回值。
         *
         * 不要直接调 [ContextCompat.startForegroundService]：targetSdk 35+ 下它可能抛运行时异常
         * 让调用点直接闪退，两条现实路径——
         * - dataSync 类型 24 小时内累计 6 小时的前台配额已用尽（Android 15 起，见 [onTimeout]）；
         * - 应用处于后台且无后台启动豁免（Android 12 起）。
         * 返回 false 表示服务未起来，调用方须提示用户；此时任务已在库里，用户回到前台重试即可。
         */
        fun start(context: Context, intent: Intent): Boolean = try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: RuntimeException) {
            if (!isStartNotAllowed(e)) throw e
            Logger.e(TAG, "前台服务启动被拒（后台限制或 dataSync 配额用尽）: ", e)
            false
        }

        /**
         * 是否为"前台服务不允许启动"异常。
         *
         * 用类名比对而不是 `catch (e: ForegroundServiceStartNotAllowedException)`：该类 API 31 才引入，
         * minSdk 26 下 catch 子句要解析这个类（低版本设备上有 NoClassDefFoundError 风险），类名比对
         * 则任何版本都能安全判定，并顺带覆盖其父类 ServiceStartNotAllowedException。
         */
        private fun isStartNotAllowed(e: Throwable): Boolean =
            e.javaClass.name.startsWith("android.app.") &&
                e.javaClass.name.endsWith("ServiceStartNotAllowedException")

        /**
         * 构造控制动作 Intent（暂停/继续/取消）。
         *
         * 页面侧用 [start] 发送，服务已存活时也能直达 onStartCommand，不再依赖 SharedFlow 命令通道。
         */
        fun buildActionIntent(context: Context, action: String): Intent =
            Intent(context, DownloadService::class.java).setAction(action)

        /**
         * 构造启动 Intent（空载信号）。
         *
         * 调用方用 [start] 启动（内含启动被拒的兜底，勿直接调 startForegroundService）。
         * 任务已在 `download_chapter` 表入库，本 Intent 不携带章节列表；服务 onStartCommand 读库续跑，
         * 避免整本大额下载把章节实体塞进 Binder 事务（TransactionTooLargeException 风险）。
         */
        fun buildStartIntent(context: Context): Intent =
            Intent(context, DownloadService::class.java)

    }
}
