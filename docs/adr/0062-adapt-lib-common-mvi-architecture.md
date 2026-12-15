# 适配 lib_common 0.5.0：全面迁移至 MVI 架构并退场本地胶水

Status: accepted

上游基础库 `lib_common` 升级至 0.5.0 后移除 MVVM 基类、`BaseApplication.context` 与 View 绑定胶水，全面转向 Compose MVI 体系。决定跳过未曾发布的 0.4.0，将全仓一次性迁入 `MviViewModel`、`BaseMviComposeActivity`、`BaseComposeActivity` 及上游状态控制器，并退场仓内自建的 `SingleNoticeSlot` 与 `PageSession`/`PageSignal`（本决定取代 [ADR-0057](0057-page-session-pagination-single-owner.md)）。理由：在 0.5.0 上重造旧基类或维护双轨兼容性会把本仓锁在过时抽象上，直接对齐上游单向数据流可同步删去跨模块胶水。

## 背景

- `lib_common` 0.3.2 到 0.5.0 是跨两代的破坏性升级：移除了 `com.xrn1997.common.mvvm`（`BaseViewModel`、`BaseRefreshViewModel`、`BaseModel`、`NoOpModel`、`BaseMvvmActivity`、`MvvmBinder`、`IBaseRefreshView`）、旧版 `BaseActivity`、`BaseApplication.context` 静态上下文暴露，以及自定义图标按钮 `TextInButton`。
- 0.5.0 在 `com.xrn1997.common.mvi` 提供了完整替代：`MviViewModel<S, I, E>`、`BaseMviComposeActivity`、`BaseComposeActivity`、`RefreshController`、`PaginationController`、`UiText`、`OverlayContainer` 与 `CollectSideEffect`。
- 本仓此前在 `lib_book_common` 自行维护两份胶水以弥补旧 MVVM 基类的短板：`SingleNoticeSlot` 用于把一次性语义结论塞进 StateFlow 等页面消费，`PageSession`/`PageSignal` 用于替 `BaseRefreshViewModel` 维持游标、在途闸门与信号顺序（ADR-0057）。进入 MVI 后，ViewModel 原生拥有 `Effect` 通道与有序的 `PaginationController`/`RefreshController`，这两份本地胶水与上游重复。
- 0.4.0 从未在 Maven 中央仓库发布，迁移期间本仓在根 `settings.gradle.kts` 通过 `includeBuild("lib-common-build")` 联调本地 `0.5.0` 源码。

## 决定

1. **全仓功能模块一步迁入 `lib_common 0.5.0` MVI 体系**：
   - 有状态页面继承 `BaseMviComposeActivity<S, I, E, VM>`（统一接收 `PageContent(state)`、`handleEffect(effect)` 与 `onPageAttached()` 驱动的首次加载）；纯展示或独立宿主页面继承 `BaseComposeActivity`；
   - ViewModel 继承 `MviViewModel<S, I, E>`，业务状态收敛为不可变 `UiState`，页面操作经 `UiIntent` 派发，一次性提示/导航/键盘收起/关页经 `UiEffect` + `UiText` 发出。
   理由：跳过未发布的 0.4.0 避免做两次中间适配；`State / Intent / Effect` 让状态变化与副作用在纯 JVM 单元测试里可直接经 StateFlow 与 Turbine 断言，不再依赖基类内部 Channel。

2. **废除 `BaseModel` / `NoOpModel` 约束，仓库与窄面恢复纯净 Kotlin 类型**：
   - 删去所有 Repository 对 `BaseModel` 的继承，不再传递 `NoOpModel()`；
   - [ADR-0055](0055-book-repository-narrow-faces.md) 中为配合旧基类 `M : BaseModel` 而写成抽象类的 `ShelfRepository` 改回纯 `interface`。
   理由：`MviViewModel` 不要求 Model 泛型基类，拿掉这一历史约束后，`BookRepository` 等纯 JVM 单测不再隐含任何基类继承假设。

3. **退场 `SingleNoticeSlot` 与 `PageSession` / `PageSignal`，并取代 ADR-0057**：
   - 删除 `lib_book_common` 里的 `SingleNoticeSlot` 及其测试；搜索、分类选书、详情、编辑作品信息与下载中心改由各自的 `UiEffect` 下发语义结论或携带 `UiText`，并在页面侧 `handleEffect` 消费；
   - 删除 `PageSession`、`PageSignal` 与 `PageSessionTest`；书评区（`BookCommentsViewModel`）与分类选书（`ChoiceBookViewModel`）改用上游 `RefreshController` 与 `PaginationController`（`BookCommentsViewModel` 采用 `PaginationController(initialPage = 1)`）；`SearchViewModel` 与 `LibraryViewModel` 的刷新与加载更多态同切 `RefreshController`。
   理由：一次性副作用的可靠重放与收集已由 `MviViewModel` + `BaseMviComposeActivity` 承担；分页游标、并发在途闸门与刷新结束顺序已由上游 `PaginationController` + `RefreshController` 单点收口，继续保留本地会话只会造出两套并行分页状态机。

4. **`FailureReport.kt` 收口为纯 Kotlin 顶层函数**：
   - 将原先挂在 `BaseViewModel<*>` 上的扩展方法改为顶层 `shouldSilenceFailure` 与 `reportFailure(tag, exception, message, onShow)`；
   - ViewModel 失败分支通过回调发出 `UiEffect`，页面或独立作用域场景通过回调弹出提示，A0230 会话过期静默判据仍在单一函数内。
   理由：不绑定任何 ViewModel 基类即可在 ViewModel、Activity 与控制器中复用，同时保持纯 JVM 可测性。

5. **解除 `BaseApplication.context` 依赖，显式初始化进程级配置与密度换算**：
   - 删除所有对 `BaseApplication.context` 的调用：`BookApplication` 暴露 `requireApplication()` 供 `LoginProvider` 从 TheRouter 侧取 Hilt 入口时按需取值；`SPUtil` 改为在 `BookApplication.onCreate()` 的 `:js` 隔离进程门**之后**调用 `SPUtil.init(applicationContext)`；
   - `ReadBookControl` 移除初始化期对 `BaseApplication.context` 的读取：段距以 dp 保存，由阅读页按当前 Compose `density` 换算为像素，不在单例初始化时固化 px；纯 JVM 与 Robolectric 测试显式通过 `SPUtil.init(...)` 注入上下文。
   理由：遵循 `AGENTS.md` 对 `:js` 沙箱隔离进程的无侵入启动要求，并使单例初始化不再强绑全局静态 Application 上下文。

6. **共享 ViewModel 的页面级首次加载收进 `onFirstLoad()`**：
   - 当同一 `@HiltViewModel` 同时服务只读角标订阅方（如书架页读取 `DownloadManageViewModel.uiState.remainingCount`）与完整页面宿主（`DownloadManageActivity` 继承 `BaseMviComposeActivity`）时，首次拉取列表、恢复待办状态等页面级初始化放到 `MviViewModel.onFirstLoad()` 中，仅由 `BaseMviComposeActivity` 在页面附着时触发一次。
   理由：避免仅订阅计数状态的宿主在组合时意外拉起下载管理页的初始化流程。

## 边界

- **本地联调不提交**：根构建默认使用中央坐标。`lib_common 0.5.0` 发布前按[开发指南](../development.md#lib_common-的本地联调)显式启用本地源码验证迁移，提交前仍须等 0.5.0 发布到 Maven 并验证默认构建。
- **不跨仓引用上游 ADR**：本篇只记录本仓的适配边界与本地退场决定；上游状态机实现细节以上游源码与 KDoc 为准。

## 下游影响

- `lib_book_common`、`lib_ebook_api`、`module_main`、`module_login`、`module_me`、`module_find`、`module_book` 的全部 Activity、Page、ViewModel 与 Repository 完成 MVI 切换，源码中无任何 `com.xrn1997.common.mvvm`、`BaseModel`、`NoOpModel`、`MvvmBinder`、`BaseApplication.context`、`SingleNoticeSlot` 或 `PageSession` 的兼容代码或类型引用（ADR 与注释中的历史说明除外）。
- `BookCommentsViewModelTest` 借助纯 Kotlin MVI 与 `PaginationController` 脱离 Robolectric 依赖，改为纯 JVM 测试；`ChoiceBookViewModelTest` 仍保留 Robolectric 运行环境，两者都通过真实 `Dispatchers.IO` 轮询等待异步结果。`BookDetailViewModelSourceTest` 与 `BookSourceViewModelTest` 采用 Turbine 校验 `uiEffect` 流；其余 ViewModel 用例以 `uiState`、调用记录与轮询为主。
- `MePageViewModel`、`SettingViewModel`、`ModifyViewModel` 与 `DownloadManageViewModel` 原先用 `WhileSubscribed(5_000)` 收集的 Room / SharedPreferences 源流，迁移后改为在 ViewModel 生命周期内常驻收集：MVI 的单一 `uiState` 由 ViewModel 维护，不再在页面侧另挂 `stateIn`。有意接受「页面不可见但 ViewModel 尚存时仍监听」这一取舍，以换取状态单源与构造期即时的 `uiState`；后续如需省电，应在 MVI 基座层统一引入订阅感知，而不是回到页面级多流。
- [ADR-0057](0057-page-session-pagination-single-owner.md) 状态变更为 `superseded by 0062`。

## 被否方案

- **先适配 0.4.0 再逐步过渡到 0.5.0**：被否。0.4.0 从未发布，分两步改造只会引入毫无价值的中间态与重复测试重写。
- **在 `lib_book_common` 内保留旧 MVVM 基类 / `SingleNoticeSlot` / `PageSession` 兼容层**：被否。等于把已淘汰的命令通道与分页胶水搬进本仓长期维护，违背单一事实源并阻碍各模块拥抱 `UiState` / `UiIntent` / `UiEffect` 的统一可测模型。

锚点：`gradle/libs.versions.toml`；`lib_book_common` 的 `BookApplication`、`SPUtil`、`FailureReport.kt`、`ShelfFaces.kt`；`module_book` 的 `BookCommentsViewModel`、`DownloadManageViewModel`、`BookReadViewModel`、`ReadBookControl`；`module_find` 的 `ChoiceBookViewModel`、`SearchViewModel`、`LibraryViewModel`；`module_me` 的 `SettingViewModel`、`CacheManageViewModel`；`module_login` 的 `LoginViewModel`、`RegisterViewModel`、`ModifyPwdViewModel`；`docs/architecture.md` §2–§3、§6.5。
