# 业务失败统一上报，已失效的会话只提示一次

Status: accepted

同一登录可能有多个请求同时失败。会话过期由前台宿主提示，页面再各自弹出错误会造成重复提醒。业务失败则需要保留页面上下文，例如首屏重试、保留已有列表或给出上传失败的原因。

## 决定

- `lib_book_common` 的 `reportFailure` 统一识别已处理的会话失效。这个判断依赖 ebook 的账号协议，因此保留在应用内。会话的清理和提示归属见 [ADR-0065](0065-session-ownership.md)。
- 其他失败只回调一次。页面选择行内提示或一次性副作用，刷新与分页的收尾独立执行。成功提示仍由各页面决定。
- `userMessage` 为未确认的续期结果提供中性提示，其他错误保留原消息。页面可以传入更具体的说明，最终显示时为空则使用通用提示。

顶层函数可供 ViewModel、页面和控制器直接调用，无需依赖基类或 Android 上下文。见 [ADR-0062](0062-adapt-lib-common-mvi-architecture.md)。

锚点：`FailureReport.kt`、`FailureReportTest`、`CommentFeed`。
