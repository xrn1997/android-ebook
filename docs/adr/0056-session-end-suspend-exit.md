# 清会话的线程与取消约定由挂起出口承担

Status: accepted

退出会话必须完成同步写盘。让各页面自行安排线程和取消时机，容易在退出页面的同时取消清理，又可能在主线程阻塞界面。

`endSession(expected)` 将条件检查与清理交给 IO 线程，收尾不受页面取消影响。返回值仅表示是否仍是本次登录，避免旧操作关闭新账号的页面。若清理未落盘，记录风险，调用方不重复弹窗。

换址和启动补清必须根据持久化结果决定是否保留标记，因此直接调用同步的 `clearSession()`。启动时必须赶在首个请求前完成，其余操作在后台执行。

过期与跨账号的判断见 [ADR-0065](0065-session-ownership.md)。

锚点：`UserSessionManager`、`AndroidUserSessionManagerTest`、`BookApplicationStartupResetTest`。
