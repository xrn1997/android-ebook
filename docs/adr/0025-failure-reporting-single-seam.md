# 失败处置收口 lib_book_common：文案纯函数 + 会话过期静默由 reportFailure 统一承担

Status: accepted

三个模块八处会话过期静默分支逐字抄写且口径已经分叉（`module_me` 对本地异常取 `message.orEmpty()`，另两个模块写的是 `"${exception.message}"`——null 消息会把字面量 "null" 弹给用户），决定收口到 `lib_book_common` 的 `FailureReport.kt`：`Throwable.userMessage()` 纯函数选文案 + 顶层 `reportFailure(tag, exception, message, onShow)`（随 [ADR-0062](0062-adapt-lib-common-mvi-architecture.md) 迁入 MVI 后由原 `BaseViewModel<*>.reportFailure()` 扩展解耦为纯 Kotlin 函数）通过回调由宿主发出副作用或弹提示（或按会话过期静默）。同时删除 `module_me` 的 `ViewModelErrors.kt` 与 `module_book`/`module_login` 三份同体的 `private fun toastFailure(...)`，各调用点一律写 `reportFailure(...)`。

## 背景

被复制的不是几行样板，而是一条不变量：A0230（access token 过期）由网络层收口——单飞静默刷新，刷不回来就发「会话过期」事件，由全局订阅方统一处置（清会话 + 提示 + 跳登录）。因此每个业务调用点在 `onFailure` 里**必须只记日志、不再弹 Toast**，否则同一件事响两遍。这条不变量原先靠手写维持，散在三个模块的八个分支里，`module_me` 抽了个 `internal fun errorText(exception)` 管文案但 `internal` 出了模块就看不见，于是另外两个模块各自把同一段 `if (exception is ApiException) ... else ...` 内联重写，第九个 ViewModel 的作者必须先知道这条不变量存在否则一定会写错。

## 决策

1. **纯函数与单一上报入口**：文案选取是纯函数（可在 JVM 直测，见 `UserMessageTest`），上报动作在 `FailureReport.kt` 经 `reportFailure(tag, exception, message, onShow)` 统一承担。调用点塌缩成一行 `reportFailure(...)`；需要固定前缀的（如「上传头像失败：%1$s」）由调用方拼好文案传入，前缀资源仍归各模块。统一接口让新增 ViewModel 不再需要知道会话过期的判断细节。
2. **落 `lib_book_common`，不落 `lib_common`**：这段逻辑依赖 `lib_ebook_api` 的 `CoroutineAdapter.ApiException` 与 `SessionExpiredException`，是 ebook 域的契约；外部基类库 `io.github.xrn1997:common` 不认识它们，也不该为了本 App 的错误码模型改接口。按本仓的上浮判据（项目专属件被 ≥2 个功能模块使用才进 `lib_book_common`），三个模块八个调用点早已过线。
3. **做成顶层纯函数而不是往基类加方法**：基类已随 MVI 迁移移除（[ADR-0062](0062-adapt-lib-common-mvi-architecture.md)）；`reportFailure` / `shouldSilenceFailure` 以顶层函数放在 `FailureReport.kt`，不绑定任何 ViewModel 基类，ViewModel、Activity 与控制器都能复用。
4. **`reportFailure` 返回「是否为已静默的会话过期」**：「我的评论」页在两类失败下的覆盖层形态不同（过期时不摆「暂无数据」，交给全局跳转处置）。没有这个返回值调用方就得把 `isSessionExpiredHandled` 那条判断再抄一遍，收口等于白做。
5. **口径统一为 `message.orEmpty()`**：顺带修掉分叉——无消息的本地异常现在弹空串而不是 "null"。

## 权衡

- **不把它做成「自动提示一切」的通用包装**：只有失败需要静默分支，成功提示的文案仍由各调用方自己发出副作用或提示。把两者捆成一个方法会让「弹什么」这件事失去调用方的控制，也把不属于认证域的假设塞进公共出口。
- **不用 `Result.onFailure` 的高阶封装（如 `result.reportOnFailure()`）**：调用点常要在失败分支里顺带收尾（收覆盖层、停下拉刷新、保留已有列表），传 lambda 进封装会让这些收尾藏进闭包；现状「一行上报 + 顺序执行收尾」更好读。
- **会话过期判断留在 `CoroutineAdapter` 的 companion 上**：它是网络层的产物，`reportFailure` 只是唯一消费者而非拥有者；把 `SessionExpiredException` 搬来搬去会让网络层与共享层互相引用。

## 下游影响

- 13 个调用点改为一行 `reportFailure(...)`：`module_me` 评论 2 + 资料修改 2、`module_book` 评论区 3、`module_login` 登录 1 + 注册 2 + 改密 3；三份 `toastFailure` 私有实现与 `ViewModelErrors.kt` 全部删除。新增 ViewModel 的失败分支一律写 `reportFailure(...)`，不再自己判 `isSessionExpiredHandled`；确需按两类失败分流收尾时用它的返回值。
- 用户可见的变化只有一条：无消息的本地异常不再弹字面量 "null"。**残留（已知未修）**：这类异常现在弹的是一条**空文案 Toast**——比 "null" 好，但仍不是通用兜底文案。做兜底要把字符串资源（即 `Context`）引进 `userMessage()` 这个纯函数层，与「口径是纯函数、可 JVM 直测」的取舍相冲，本轮不做；有消息的本地异常显示的是英文系统文案（如 OkHttp 的 `Unable to resolve host`），那是收口之前就有的问题，同样不在本轮范围内。
- 测试：`UserMessageTest`（3 例）锁三条文案口径；`FailureReportTest`（2 例）锁分支判定——过期失败判为「已静默」、业务与本地异常都不属于该分支。变异检验做过：改分支后测试失败、还原后通过。提示内容与关页现在经各宿主的 `UiEffect` 下发，可在 JVM 测试中直接断言。

锚点：`FailureReport.kt`；`UserMessageTest`；`FailureReportTest`
