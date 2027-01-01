# 登出由登录模块撤销服务端凭证，由会话管理器清理本地登录

Status: accepted

设置页在 `module_me`，登出接口属于 `module_login`。功能模块互不依赖，独立运行设置页时也必须能够退出。

## 决策

1. `lib_book_common` 的 `ILoginProvider.logout()` 只负责服务端作废。`module_login` 经 TheRouter 提供实现，通过 Hilt 入口取得 `UserRepository`。登录与表单校验留在登录模块。
2. 设置页将确认框绑定到打开时的登录。`SettingViewModel` 拒绝过期确认和重复请求，在 ViewModel 作用域内先尝试服务端登出，再调用 `endSession(expected)`。缺少 provider、网络失败或离页取消都不能阻断本地清理。旧请求无法退出后来登录的账号。
3. 服务端改密会使旧凭证失效，改密成功只结束对应的本地登录。线程和取消约定见 [ADR-0056](0056-session-end-suspend-exit.md)，登录归属见 [ADR-0065](0065-session-ownership.md)。

将两步都放进 provider 会让独立运行的设置页失去本地退出能力。若由 Activity 串行调用，转屏可能中断退出。

锚点：`ILoginProvider`、`UserRepository`、`SettingViewModelTest`、`ModifyPwdViewModelTest`。
