# 宿主只发语义结论：文案映射归页面，登录发码倒计时收单主

Status: accepted

宿主判断操作结果，页面负责翻译。这样多个页面能复用同一类结果，切换语言后也能按当前资源显示。约定适用于新增和本次调整的宿主，存量随功能维护逐步迁移。

## 结果与提示

- 宿主发出语义、数量或异常。页面用穷尽的 `when` 映射资源文案。搜索和分类选书共用 `findNoticeText`，通用失败避免暴露异常中的内部地址。
- 带原因的失败在页面交给 `reportFailure`，统一处理会话过期（ADR-0025）。成功、启动受限、评论迁移未完成等无异常的结论交给页面提示。
- 一次性提示通过 `UiEffect` 发送，在 `handleEffect` 或 `CollectSideEffect` 消费，避免重组重复弹窗。需要持续显示的内容放在状态里，见 [ADR-0062](0062-adapt-lib-common-mvi-architecture.md)。

## 发码冷却

注册和找回密码共用 60 秒的重发限制。各自的 ViewModel 持有一个 `CodeResendCountdown`，旋转屏幕后继续计时。重启时取消旧任务，避免两条循环同时递减。只有登录模块使用这套计时规则。

锚点：`findNoticeText`、`SearchViewModelTest`、`BookDetailActivity.handleEffect`、`CodeResendCountdownTest`。
