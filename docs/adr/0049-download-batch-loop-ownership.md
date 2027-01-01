# 下载批次循环与终态判定收进纯 JVM 类

Status: accepted

服务取不到下一章时，队列可能已空，也可能只剩按书暂停的任务。两者需要不同的通知和停服行为。将这一判定交给 `DownloadBatchLoop`，使队列策略可以独立于 Android 服务验证。

## 职责

- `DownloadRunner` 执行一章，重试耗尽才出队。执行中撤销或升级的任务不能由旧请求报成功。
- `DownloadBatchLoop` 逐章取任务，无可运行项时先清孤儿再计数。空队列返回 `Finished`，尚有暂停书返回 `PausedRemaining`。全局暂停或执行中断用 `Interrupted`，保留恢复入口。
- `DownloadCoordinator` 串行处理命令，重复启动只要求重查队列。暂停、取消后再启动要等上一批退出。它按批次汇总完成、跳过和保留旧缓存的结果，撤销与暂停不计成功。
- `DownloadService` 负责前台生命周期和通知。停服交给 `stopSelfResult` 核对启动编号，防止旧批次停止刚收到新命令的服务。空启动和取消都不提示下载成功。

保留前台服务和通知入口，换成后台调度器会改变用户主动开始、暂停与恢复的时序。配额处理见 ADR-0018。

锚点：`DownloadBatchLoop`、`DownloadCoordinator`、`DownloadService.finishBatch`、`DownloadBatchLoopTest`、`DownloadCoordinatorTest`。
