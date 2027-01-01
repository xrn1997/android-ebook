# 架构事实源

> 本文件描述**当前**的模块结构、核心接缝与领域不变量。为什么这样选、放弃了什么见 [`docs/adr/`](adr/)；构建、运行、测试见 [`docs/development.md`](development.md)；术语见 [`CONTEXT.md`](../CONTEXT.md)。
>
> 只写现在时。历史与变更过程不写在这里；需要历史时读 ADR、CHANGELOG 或 git。接线细节（具体调用方式、基类钩子、内部机制）以相关代码与 KDoc 为事实源；本文件只锁稳定结构与不变量。

## 1. 模块与依赖方向

功能模块只直接依赖 `lib_book_common`，彼此独立。`module_app` 组装各模块，`lib_book_common` 向功能模块暴露书源、API、数据库和通用 UI 所需的类型。

- `lib_book_common` 与 `lib_book_source` 都对 `lib_ebook_api`、`lib_ebook_db` 并列 `api` 依赖；`lib_ebook_api → lib_ebook_db` 这条边不存在。
- `lib_book_source` 是书源解析专用层：原生解析器 + 脚本书源解释器（规则词法/求值/取文）+ `:js` 沙箱执行器（vendored QuickJS + JNI 桥）。
- `lib_ebook_db` 是基础库，无交叉依赖。

```
module_app        → 应用入口（@HiltAndroidApp），组装所有功能模块
module_main       → 主页、启动页
module_book       → 书籍阅读、管理、评论、本地书导入（含阅读器与下载，全部 Compose）
module_find       → 书城、搜索、书库浏览、书源管理
module_me         → 个人中心、头像、评论管理、版本更新检查
module_login      → 登录/注册/密码（Compose UI，Coroutines）
lib_book_common   → 项目专属共享件：ebook 域共享 UI（com.ebook.common.ui）与 Provider 接口；
                    通用工具类与基类归口依赖的 lib_common
lib_book_source   → 书源解析专用层：原生解析器、脚本书源解释器、`:js` 沙箱执行器
lib_ebook_api     → 网络层：Retrofit 服务、数据实体、OkHttp 拦截器
lib_ebook_db      → Room 数据库实体和 DAO
build-logic/      → 自定义 Gradle 约定插件（统一构建配置）
```

`lib_common`（android-foundation）是仓库外的共享基类库。根 `settings.gradle.kts` 默认使用 Maven 中央坐标，显式启用本地联调时通过 `lib-common-build` 替换该依赖，操作见[开发指南](development.md#lib_common-的本地联调)。

## 2. 模块化与跨模块协作

- `xrn1997.android.component` 为五个功能模块统一配置 Compose、资源测试与混淆。集成态是 Android 库，独立态是带 [调试宿主](../debug-host/src/debug/) 的应用。构建开关与模拟绑定见[开发手册](development.md#3-模块独立运行与-mock)。
- 业务导航用 TheRouter。`module_main` 通过 `provider/` 接口组合书架、书城和我的。切换 Tab 等宿主能力用可空回调向下传递，子页面可独立运行。
- `module_book` 按阅读、详情、书架、评论、下载、导入和书库同步分包。页面经仓库表达业务操作，跨表写入由公共层协调。模块内下载队列由 `DownloadRepository` 负责。
- 页面统一 Compose 和 MVI，异步使用 Coroutines 与 Flow。

## 3. Compose 体系

### 3.1 基类与页面结构

lib_common 0.5.0 统一提供基于 Compose 的 MVI 基类与状态控制器（[ADR-0062](adr/0062-adapt-lib-common-mvi-architecture.md)）。

```
BaseComposeActivity
  └── BaseMviComposeActivity<S : UiState, I : UiIntent, E : UiEffect, VM : MviViewModel<S, I, E>>
```

- 抽象方法：`PageContent(state: S)` (Composable)；按需覆写 `handleEffect(effect: E)`（消费一次性副作用）与 `MviViewModel.onFirstLoad()`（页面附着后仅执行一次的初始化加载）。
- **持有 ViewModel 的页面必须继承 `BaseMviComposeActivity`**（而非裸 `BaseComposeActivity` + 手动 `by viewModels()`）：基类通过 `collectAsStateWithLifecycle` 收集 `uiState`、通过 `CollectSideEffect` 收集 `effect`、并托管 `onPageAttached()` 触发 `onFirstLoad()`。独立嵌入或底部导航 Tab 页使用 `hiltViewModel()` 配合 `CollectSideEffect` 与 `RefreshController` / `PaginationController` / `OverlayContainer`。
- 统一提供：Toolbar（`enableToolbar()` 开关、`showBackButton()` 返回箭头、`toolbarTitle` 标题）、状态栏 insets 自动处理（`enableFitsSystemWindows()` 开关）、覆盖层容器（`OverlayContainer` 承载加载/空态/网络错误覆盖层）。

### 3.2 主题与阅读器两层口径

全局主题由基类经 lib_common 的 `AppTheme` 装配点提供，子类**一律**不在 `PageContent` 中重复包裹 MaterialTheme。阅读界面分两层：

- **正文层**用「阅读背景主题」（`ReadBookControl` 四档纸张色），不随深浅色切换；
- **控制器层**（顶/底栏、目录抽屉、亮度/字体/设置面板、弹窗）继承全局主题，随外观主题模式走浅色或深色。

其余场景禁止硬编码颜色；Compose 页面遵循 Material Theme 语义色（`MaterialTheme.colorScheme`）。

**阅读设置只有一个可观察出口**：字号、纸张、点击/按键翻页开关与翻页方式都落在 `ReadBookControl.settings`（`StateFlow<ReaderSettings>`）里；面板写入即推进快照，正文与各面板收集同一份，页面不再维护版本号计数器或镜像 state（「改了设置但不重组」这类静默失效因此没有生长空间），`ReadBookControlTest` 锁住「每次写入推进快照、越界不推」。按键回调与导航判据仍直读单例属性（与快照同源，Activity 回调不必再引一层订阅）；面板需要宿主配合的只剩翻页方式切换（要快照旧行数并同步导航判据，见 §8）。

### 3.3 Hilt 与 Application

```kotlin
@HiltViewModel
class XxxViewModel @Inject constructor(
    private val repository: XxxRepository,
) : MviViewModel<XxxState, XxxIntent, XxxEffect>(XxxState())

@AndroidEntryPoint
class XxxActivity : BaseMviComposeActivity<XxxState, XxxIntent, XxxEffect, XxxViewModel>() {
    override val viewModel: XxxViewModel by viewModels()
    // override fun PageContent(state: XxxState) { ... }
    // override suspend fun handleEffect(effect: XxxEffect) { ... }
}
```

- **纯依赖注入、无 Model 基类约束**：Repository 不再继承任何基类，ViewModel 直接注入所需 Repository 或窄面并继承 `MviViewModel<S, I, E>`（**不得直继 `androidx.lifecycle.ViewModel`**）。共享 ViewModel 若需区分「仅读状态（如角标计数）」与「页面首次加载」（如 `DownloadManageViewModel`），把页面级拉取收进 `onFirstLoad()`。
- `BookApplication` 与各入口在 `super.onCreate()` 后先判断 `SandboxProcess.isInIsolatedProcess`。Hilt 在 `super` 内完成字段注入，`Application` 禁用 eager `@Inject` 字段。主题、`ReaderPreferences`、会话和内容对账仅在主进程装配，重对象用 `EntryPointAccessors` 按需获取。

### 3.4 无状态根与预览

页面外壳负责收集状态和注入依赖，无状态根接收不可变状态与回调。切 Tab、调亮度等宿主能力按需传入，预览不依赖 Hilt（ADR-0041）。新页面及本次改动的旧页面遵循此约定。

- 预览与组件就近放置，使用 `AppPreview` 和 `@PreviewLightDark` 查看日夜主题。动态取色另用 `@PreviewDynamicColors`。
- 通用数据放在 `ui/preview/PreviewSamples`，业务样例随页面维护。多种状态可用 `@PreviewParameter` 提供。
- 只为可能回归的行为写渲染测试，例如大字体下的关键操作仍可触达、错误后仍能重试。纯样式变化用预览检查。
- 阅读器预览覆盖控制栏、目录和弹层。正文依赖真实窗口与实测排版，在设备上检查。

### 3.5 一次性结论与文案分层

宿主（ViewModel / 控制器）只发**语义结论**，不取字符串资源：结论类型只带语义、数字，以及需要上报的失败档所带的 cause；页面用**不带 `else` 的 `when`** 映射成句子。页面文案优先进 `strings.xml`；通用失败沿用异常自带的用户可读消息，取不到才用资源兜底（这一档不随语言切换）。承载件是各 MVI 宿主的 `UiEffect` 通道（`sendEffect` 发出、`BaseMviComposeActivity.handleEffect` / `CollectSideEffect` 消费；非动态文案亦可用 `UiText.Res`），取代了随 0.5.0 MVI 迁移退场的 `SingleNoticeSlot`（[ADR-0062](adr/0062-adapt-lib-common-mvi-architecture.md)）。

- 采用本约定的宿主：`FindNotice`（搜索页与分类选书页共用 `findNoticeText`）、`BookDetailNotice`、`EditBookNotice`、`DownloadCenterNotice`、阅读器滚屏边界的 `ScrollEdge`。句子只在页面那一处拼，新增一档结论时映射处编译不过。
- 带异常的失败由页面调用 `reportFailure`，会话过期不重复提示（ADR-0025）。无异常的结果通过 `UiEffect` 或页面 Toast 提示。
- 新增或修改宿主时遵循 [ADR-0061](adr/0061-semantic-notice-layering.md) 的语义分层约定，存量随改动迁移。

## 4. 数据与存储

### 4.1 Room 主键与写事务

- 书架以 `note_url` 定位，`entry_id` 标识本次入架。目录行以 `(note_url, content_ref)` 为主键，下载任务以 `(note_url, dur_chapter_url)` 唯一。两本书可引用相同章节。同一任务再次入队沿用自增 `id`。见 [ADR-0066](adr/0066-shelf-entry-identity.md)。
- `ShelfEntryFetcher` 取详情和目录。`ShelfEntryStore` 在一笔写事务中维护书架、章节、书籍信息和评论键。事件只在提交后发送。重复入架返回同源的实际条目并保留校准和进度，异源冲突拒绝覆盖。试读换源只新增目标，已入架换源还要核对原条目并迁移关联键。
- 删除、换源、替代和目录追加在提交前核对当前条目。`saveProgress` 在切到 IO 前按请求顺序串行化，按条目身份条件更新进度列。位置超出非空目录时钳至有效范围并丢弃失配锚点。允许主动回读，禁止用最大页码代替最后一次保存。
- `BookRepository` 分别实现 `ShelfRepository`、`ContentReader`、`ChapterTocSync` 和 `CommentKeys`。功能模块只注入所需接口。文件和书架的联合变更共用 `BookStore.changeLibrary`，启动对账由应用入口发起。

### 4.2 Schema 演进

改实体必须接迁移链：version +1、在链上追加紧邻的 `MIGRATION_n_n+1`（不跳版、不删旧迁移）、提交 Room 生成的新 schema JSON；禁止启用 `fallbackToDestructiveMigration`。

v10 为已有书架行分配 `entry_id`，保留存量章节、阅读进度和有效任务编号。迁移范围见 [ADR-0066](adr/0066-shelf-entry-identity.md)。

### 4.3 目录事实源与追更

`chapter_list` 是在架目录的事实源。详情先展示已有内容，再同步目录。阅读器到达末章时检查章数，能读到限频期间其他入口追加的网络章节，也能读到本地导入刚补入的章节。本地书不查询书源。计数只用于跳过无增长的回读。详情和阅读器共用 `readGrowth`，以最终快照核对地址、入架身份、归属源与实际章数增长。阅读器还要核对当前会话。`durChapter` 是列表位置，`durChapterIndex` 是稳定的章节序号，可能有洞。

`ChapterTocDiff` 按 `content_ref` 确认本地章节仍保持原顺序，只追加尾部。新序号从本地最大值加一开始。重复引用或结构分叉保留旧目录与缓存。解析只修改隔离副本，事务内重读归属和当前目录，再判定并写入。

`UpToDate`、`Diverged` 和 `Appended` 记录检查时间。网络失败、旧请求和空结果异常不推进限频。只有追加成功发 `BookShelfEvent.ChaptersUpdated`。

## 5. 认证与会话

- 邮箱登录需取得有效用户 ID 与双 token 后才能建立会话。`AccountSignIn`、`AccountPassword`、`AccountProfile` 和 `SessionRefresh` 各自提供调用方所需能力。`UserEnvelope` 统一解释业务码和空载荷，账号仓库不重复拆信封。刷新直调端点，避免递归。见 [ADR-0059](adr/0059-account-faces-envelope-in-seam.md)。
- `AndroidUserSessionManager` 持有登录身份。`SessionReader.currentUser` 供路由和页面共用，`SignedInUser.profile` 随该次登录更新。`user_session` 保存身份与 refresh token。升级只读取同一账号的旧资料，清会话时一并清除旧键。access token 仅驻 `TokenHolder`。
- `SessionVersion` 区分登录、凭证和续期轮次。发送、刷新、重放和写回都要核对请求归属。并发 A0230 共用刷新结果，取得新凭证后最多重放一次。旧登录的请求无权操作新会话，即使 UID 相同。见 [ADR-0065](adr/0065-session-ownership.md)。
- `SignedInPage` 绑定一次登录，在排队的请求启动时和挂起后提交结果前核对归属。凭据轮换不打断请求。退出或重新登录会取消旧请求，评论、书源同步和进度页关闭，书目与凭据页重新绑定并更换文件选择器的会话标识。
- 账号服务通过过期响应头 `X-Refresh-Recovery: S256` 声明支持恢复。`AndroidUserSessionManager` 在首次请求前把本轮证明保存到 `user_session`，请求只带摘要。恢复时提交原值，换入新凭证、重新登录或清会话时删除证明。
- 退出确认框和改密表单绑定打开时的登录，提交和清理都核对归属。确认退出后即使页面销毁，也会调用 `endSession(expected)`。过期由刷新器完成条件清理，`SessionExpiryAlerts` 在可交互页面消费一次提示，重新登录会撤销待消费提示。业务调用经 `reportFailure` 处理失败。
- `ServerAddressStore.current()` 供设置页编辑，`effective()` 是本进程网络栈和白名单共用的快照。未配置时登录提示设置地址。裸主机默认 HTTPS 443，显式 HTTP 默认 9090。除本机回环外，HTTP 需二次确认，未确认的旧地址仅可编辑。换址或清除配置后清会话并重启，清理未落盘保留启动补清标记。
- 仅白名单内账号服务可带凭证。书源和版本检查分别用 `@Named("source")` 与 `@Named("release")` 客户端。调试日志不记录请求及响应正文。系统备份与设备迁移只允许主题和阅读配置，见 [ADR-0067](adr/0067-backup-boundary.md)。
- 登录、注册和改密表单在请求期间拒绝重复提交。注册与找回密码共用 `CodeResendCountdown`，发码成功后等待 60 秒才能重发。
- 登录拦截器分别保留目标路径和原始参数，登录后恢复原页，避免 URL 解析截断章评键。注册或找回密码后复用登录页时只回填邮箱、清空密码，登录后回首页。

### 5.1 自建书库

- `LibraryNetwork` 和 `MockLibrarySync` 分别实现修订、书目、文件、进度、授权讨论、凭据及备份接口。`LibrarySourceIndex` 只共享书源清单能力。真实请求沿用认证与连接池，禁止重定向。分页按服务端游标校验 ID，异步选择结果与待确认操作都绑定本次登录。见[书库协议](specs/library-sync-v1.md)。
- 设置入口经 TheRouter 分发。`module_find` 的 `SourceSyncPlan` 对比来源、修订与本机状态，借用 `SourceImportPlan` 预览和写入。原生规则用当前解析模型序列化，脚本保留原文。设备的启停、默认源和排序偏好不作为独立协议字段。历史恢复将选定内容按当前修订重新提交。删除服务器书源需要当前修订号，引用未解除时拒绝删除。
- `module_book` 的 `LibraryFiles` 使用系统文档选择器读写原件。下载校验后复用 `LocalImportCoordinator`，与本机导入共享互斥入口、判重和处置顺序。书库的处置回调仅随本次恢复挂起，不能消费本机批次的处置。文件键命中时先核对原件，已补章的条目不被覆盖。网络版按来源进入详情页。书库讨论、授权名单、撤权和服务器书籍删除由 `LibrarySyncViewModel` 管理。控件按 `owned` 展示，最终权限由服务端裁定。
- `LibraryProgressViewModel` 按账号和书籍 ID 展示私有进度。确认前复读服务器书目、位置与本机条目。本地原件按格式和摘要唯一匹配，网络书核对地址和来源。`ChapterPosition` 校验目标，阅读器按入架身份和章节引用重新定位，见 [ADR-0064](adr/0064-library-reading-position.md)。
- `LibraryAccessViewModel` 管理 OPDS 凭据和 ZIP 导出。签发、撤销和导出只接受发起时页面会话的确认，同账号重登也要重新确认。密码仅在创建时展示。`LibraryArchive` 按行校验清单和原件，校验通过后才写用户选择的文档。外部文档提供方中途写失败时，目标可能不完整。

## 6. 书源与内容获取

### 6.1 清单、默认源与搜索

- 应用**不内置任何书源**，也没有首启 seeding；`book_source` 表是书源清单的**唯一**事实源，表里每一行都由用户导入，任何一条源都可删、可禁用、可设默认。适配新网站优先改用户导入的 JSON 规则，而不是硬编码选择器。
- **多书源共存**：每本书按 `tag` 绑定归属书源，解析一律跟书走——书架/详情/下载取 `entity.tag`、正文取 `BookLocation.sourceUrl`，最终都经 `SourceResolver.resolveSource(url)` 拿源；生产调用点统一走 `parserOrThrow`，四档只在那里翻译一次（正文入口的本地/空白前置短路见 [ADR-0045](adr/0045-source-binding-typed-result.md) 的「边界」）。取源结果是密封的 `SourceBinding` 四档（Local / Found / Missing / Broken）。`requireParser()` / `currentParser` 已删除且**不得重新引入**：按全局默认源去解另一站点的书不会闪退，只会拉回不相干的内容。
- `SourceCatalog.observeDefaultSource()` 从 Room 的可用启用行中优先选择已记住的 URL，否则取第一条。首次导入、删除或禁用时记住新的可用选择。没有可用源时发 null，书城进入引导态。
- 搜索用 `SourceResolver.searchAcross(keyword, page, skipSourceUrls)`——「哪些源已到底」只有调用方知道，故由调用方每轮带进来（Manager 不持有搜索会话状态）。原生搜索的传输失败也**上抛**，由 `searchAcross` 收敛成该源的 `SourceFailed`（为什么不能吞成空列表，见规格 §12「失败要如实报」）。
- 搜索与换源只接收当前轮次的结果和失败。换源按同名同作者、同名、书名互相包含、仅作者相同排序，未知作者不参与匹配。每个地址保留首条匹配记录，同档保持到达顺序。
- `AggregationSession` 按关键词记录各源游标、完成状态和已见 `noteUrl`。搜索失败可重试。搜索和分类页通过 `SearchShelf` 观察在架地址集合，展示时按地址判断，搜索结果和磁盘缓存都不保存书架状态。
- `SourceParserCache` 对同一地址的解析、写入与失效串行化。写操作在 `finally` 移除旧解析器，即使提交后调用方被取消也生效。默认源和其他源共用同一缓存。
- **书源接口按调用方分四面**：`SourceResolver`（取 parser、聚合搜索、分类入口）、`SourceCatalog`（清单/默认源订阅、格式查询）、`SourceAdmin`（增删、启停、设默认）、`SourceCodec`（JSON 导入导出）。解析/搜索/分类路径只注入 `SourceResolver`，书城注入 `SourceCatalog` + `SourceAdmin`，设置页注入 `SourceCatalog`，书源管理页另加 `SourceAdmin`/`SourceCodec`；`BookSourceManager` 是四者的聚合类型，只留给需要整张面的测试，生产代码不注入它。Hilt 把四个窄面各自 `@Binds @Singleton` 到同一个 `BookSourceManagerImpl`，聚合类型没有注入绑定（[ADR-0047](adr/0047-book-source-surface-split.md)）。
- `module_find` 的 `SourceImportPlan` 统一解析和预览。普通导入与书库恢复共用 `SourceAdmin.previewImport`。提交时在同址锁内核对当前行和会话，规则、启用状态等本地字段变化时保留最新值，批次继续处理其他地址。

### 6.2 脚本书源与解析层

- `book_source.format` 读写使用 `SourceFormat.raw` 的小写 `native`/`script`。书库同步和备份校验通过 `SourceFormat.libraryDialect` 映射[协议字段](specs/library-sync-v1.md#书源)。命名边界见 [ADR-0072](adr/0072-script-source-format-and-protocol-names.md)。
- `observeSources()` 同时展示原生和脚本行。`getAllSources()` 只返回原生规则供导出，按归属备份用 `getDefinition()`，脚本保留原文。
- `resolveSource` 对脚本行**永不返回 Missing/Broken、也不在取 parser 时抛**（`ScriptRuleSet.load` 惰性到首次求值才跑，坏 JSON 在那里抛类型化 `ScriptRuleParseException`）；`Missing`（没有这行）与 `Broken`（原生坏行）在 UI 上可给同一句提示，但日志必须分开。脚本失败层级已 public（ADR-0046），`lib_book_common` 可按类型处置（正文路径当前仍原样上抛）；**不得**把「这条规则解不动」折叠成「这条源已失效」。构造期抛则会在缓存锁内炸出未预期异常。
- 跨模块可见性：Kotlin `internal` 只在同模块（含同模块测试源集）可见，依赖方的 test source set 不是 friend module，故 `ChapterPageMatcher` 与 `ScriptBookParser` 的生产构造都是 public——上浮解析器时不要顺手收窄，且解析器测试必须与实现放在同一模块。`JsoupBookParser.rule` 是 internal：正文抓取已不读它（见下条），对外没有别的跨模块消费者，「缓存换成新行」由测试断言实例更换即可。
- `JsoupSourceReader` 住在 `lib_book_common`、**不随解析器迁走**：它依赖 `BookStore`/`ChapterReader`/`SourceResolver`，搬去 `lib_book_source` 就是一个 Gradle 环。它也不再需要 `OkHttpClient`：抓取在解析器一侧完成。
- **取文接缝 `BookContentParser` 由两种出身共用**：原生 `JsoupBookParser.fetchChapterText`（PageWalker + 同章分页判定 + 清理规则）与脚本解析器都实现它；`JsoupSourceReader` 只认这一面，把「取到文本之后」的存储策略（空正文不落盘、`\n` 切段、缩进归 `TextNormalizer`）写一份。error mode **不合并**（[ADR-0046](adr/0046-script-failure-hierarchy-public.md)）：原生把抓取失败裹成「章节内容解析失败」，脚本把类型化异常原样上抛。原生取文由 `JsoupBookParserTest` 用带拦截器的 OkHttpClient 在纯 JVM 下锁住（[ADR-0050](adr/0050-content-parser-seam-parity.md)）。
- 声明式求值链路全线接页面：`ScriptBookParser` 实现 `BookParser` 五面（搜索/详情/目录/发现分类/书库首屏）与 `BookContentParser` 取文接缝——聚合搜索候选含脚本行、正文读取走同一取文接缝、脚本源可搜索可加书架可全链路阅读。
- 脚本 URL 的关键词 `{{key}}` 按表单百分号编码；目录/正文翻页判据（零新增/回环/上限）与原生同套，但**不移植** `ChapterPageMatcher`。
- **书城**：顶部切换器显示所有已启用的源。`SourceResolver.getExploreEntries` 读取原生 `kinds` 或脚本 `exploreUrl`。分类入口和 `fetchLibraryData` 都尊重 `enabledExplore`，关闭后不发发现请求。分类页 `getKindBook` 只接受已展示入口的跳转。
- `SourceDefinition.Script` 的 name/url 生产填充点只有 `toDefinition`，不要解 `rule_json` 取展示信息；`getAllSources` 仍只含原生行（保留语义，不是漏改）。
- `ScriptRuleSet.unsupported` 是装载期登记的能力缺失集合，**尚未上 UI**：要出逐项警示就从这份数据接，别在解析器里另判一次。

### 6.3 规则词法、求值与取文

**规则词法层**在 `lib_book_source` 的 `com.ebook.source.script`，只回答「这条规则串被切成什么」（模式标志表、括号感知的组合符切分、`##` 替换三形态、索引方言、链式段结构、原始 JSON → `ScriptRuleSet`）。词法层自身零网络、零 Jsoup（同包里的求值/取文后端要用 Jsoup，别把这个包当无依赖层）。先切出词法层是有意的：故障可定位到「切分」、能力矩阵里有一批纯词法项、导入期可以逐条规则报告，求值与取文后端因此不必重复解析规则串。

**事实源是 [`docs/specs/book-source-rule-grammar.md`](specs/book-source-rule-grammar.md)**，与它冲突时以规格为准。两处口径是本仓规定而非上游实证：`RuleSplitter` 的 `%%`→`||`→`&&` 次序（规格 §2.3）与 `IndexSelector` 的闭区间＋「越界逐项过滤、一律不抛」（规格 §4）——改一处必须规格、实现、单测三处同步。

切分主线外另有一道**前置例外**：`@js:`/`<js>`、以 `:` 开头的正则 AllInOne 与规格 §2.5 的前导 `-`（列表反序）都在进组合符循环**之前**判出（规格 §2.2 硬约束 1「组合符不包括 js 和正则」；`()` 不计入括号深度，扫描器看不见正则字面量里的 `||`）。把这三项「统一」回切分主线的症状不是报错，而是拿链式规则去解正则、静默解错内容；反序前缀由各求值后端在产出前消费。

**HTML 侧求值入口是 `ScriptRuleEvaluator.evaluate`**：链式 / `@css:` / 正则 AllInOne 三后端、`&&`/`||`/`%%` 组合符、取值器与索引消费、`##` 替换段、`@put:`/`@get:` 变量与 `{{}}` 插值的声明式子集。三条口径：

- 「未取到值」必须是 `RuleResult.Miss`——折叠成空列表会让 `||` 分不清「这一支没值」与「取到零条」，短路整体失效。
- AllInOne 的产物是**条目×捕获组二维**（`RuleResult.Matches`），压平成一维 `$n` 字段就无从落地。
- 任何还不支持的语法一律抛类型化异常（`RuleSyntaxException`/`JsEvaluationPendingException`/`UnsupportedRuleFeatureException` 各管一种失败），返回空结果等于对用户撒谎「这个源没有这条信息」。

**JSONPath 与 URL 语义、取文层**：`JsonPathBackend` 三形态进 JSONPath；`ScriptUrlResolver`+`ScriptPageFetcher` 串起「URL 规则串 → 请求 → 响应文本」；发现页条目切分 `ExploreUrlFormat`。`{{}}` 里的算术表达式按 JS 待执行抛出，取文层不得绕过它自己算页码。三条口径：

- 原生和脚本书源共用可取消的响应读取。普通页面上限 4 MiB、目录 8 MiB，按规则指定的字符集解码。取消从请求排队到正文读完都能传到 `Call.cancel()`，不再重试。脚本仍经 `SourceNetworkExit` 外呼，宿主回复另受 `JsLimits` 限制。
- 相对落位复用 `TocPageUrl.join` 三形态语义（空白不落位；基准查询串/片段先剥掉再算目录；`http(s)://` 大小写都认；**不做点段折叠**）；`ListPageUrl` 的首页裁剪**绝不**用于脚本 URL——对算好的 URL 再裁一次会裁掉真实页码段。
- JSONPath 切片是标准半开方言（end 排他），与链式索引的闭区间分属两个语法域，不得互推；过滤器 `[?(…)]` 按不支持拒绝。

### 6.4 JS 沙箱

沙箱执行器是本仓首个 C++ 模块：`third_party/quickjs/` vendored + `lib_book_source/src/main/cpp/`，经 build-logic 的 `xrn1997.android.native` 约定插件编译。含 JS 的规则段（`@js:`/`<js>`/`js`/`bodyJs`/`init` 的 JS 分支）交沙箱执行器求值；只有**没装配执行器**的路径仍抛 `JsEvaluationPendingException`。

- **永不在主线程调沙箱**——脚本回调要回主进程，主线程调过去就是等自己；执行器客户端有主线程守卫。改它之前先想清楚回调线程模型（`HostHandler.handle` 同步、transport 是 suspend，靠 binder 线程池上 `runBlocking` 接起来）。
- **未装配执行器与执行失败是两件事**：`ctx.js == null` 抛 `JsEvaluationPendingException`（消息片段「需脚本沙箱执行器」被 `SandboxScriptJsTest` 断言，改消息会红它；`JsoupSourceReader` 侧只把类型化异常原样透出、不解析这句话）；真跑了而失败抛 `JsExecutionFailedException` 带内核原文（唯一回落口是后位 `@js:` 解引用未提供绑定时的窄例外，见规格 §9）。把两者合并成「该源已失效」会把用户支去重导一条好源。
- 沙箱外呼与取文的客户端同出 `SourceNetworkExit` 一个派生点（ADR-0058）：沙箱那路挂 `GuardedDns` 与 `SourceHostAllowlist`（host 白名单从源规则原文导出）——自己 new 一个 OkHttpClient 就等于绕过私网拒绝与白名单；取文那路（含 URL 选项 `js` 改写出的地址）首合并为等价派生，**不带**守门判定、同样永不附凭证（LAN/IP 直连源要能继续用，私网收紧另立决策）。base 一律是 `@Named("source")` 纯净客户端。
- Hilt 在 `lib_book_common` 装配 `JsSandboxHost`。`JsSandboxClient` 串行复用连接，每帧携带自己的回调代理。排队和断线重放共用原截止时间，已转发主进程回调的请求不重放。
- 每帧重建 QuickJS 上下文，重建和求值前按当前 Binder 线程更新栈限。若仍有待执行的微任务，或脚本超时、耗尽堆栈，则丢弃运行时，避免跨帧污染。

### 6.5 分页与正文跟进

- **逐页走**的机制收在 `PageWalker`（回环守卫、页数/条目上限、可选「零新增即停」）；四条链路只注入「下一页怎么算、何时停」。原生正文仍用 `ChapterPageMatcher`、脚本仍用 `ScriptPageChain`，判定函数**不合并**（规格 §7.3/§12），`PageWalkerTest` 锁机制，各链测试锁语义。
- 正文分页跟进（多页拼接）的判定基准是**目录页给出的原始章节 URL**（不对入口剥后缀），只对「下一页」候选链接剥一次分页后缀再比。对入口也剥离会让「章节号写在连字符后」的站点剥后同形而**串章**（一路跟进后续章节直到页数上限，正文错乱 + 数十次冗余请求）；「第 1 页也带后缀」的站点与此结构同形、无法靠 URL 区分，取舍是**宁漏页不串章**。边界形态由 `ChapterPageMatcherTest` 锁死。
- 列表分页（分类页/搜索页 URL 模板）的模板**必须带 `{{page}}`**，否则「加载更多」每页都在请求同一个首页；页码换算与渲染统一走 `JsoupBookParser` 的 `ListPageUrl`（它把以 `/{{page}}` 结尾的模板在首页裁掉页码段——裸路径首页 `/xuanhuan/1` 是 404），取首页也必须经它。判「到底」不能只看空页：**越界页会以 HTTP 200 重复返回首页书目**（软 404），追加页一律按 `noteUrl` 去重、无新条目即置 `hasMore=false`——列表页以 `noteUrl` 作 item key，重复条目直接抛异常。形态由 `ListPageUrlTest` 与 `BookPageMergeTest` 锁死。
- 书评和分类选书用 `PaginationController` 管理页码与在途状态，搜索按源记游标。短列表仍提供显式下一页入口。分页失败保留已有数据与重试入口，确认结束后才隐藏加载操作。
- **页内相对链接一律按当前页落位**：原生五面（搜索结果页、分类列表页含「加载更多」、详情页、目录页、正文章页）都以**本次请求的那一页**为基准，语义的事实源是规格 §6.5；基准为何归当前页、以及存量条目 `content_ref` 从此对不上而停更的后果见 [ADR-0027](adr/0027-source-pagination-boundary.md)。URL **规则串**（`searchUrl`/`discoverUrl`）此刻没有「当前页」，非绝对形态按源根拼（`BookSourceNetwork.absoluteUrl`），但形态判据与 join 前三条对齐。**点段折叠不做**：`../x.html` 按拼接原样保留，请求侧 `HttpUrl` 归一化后页面取得到，代价是 `content_ref` 存未归一串——补折叠会让当前正常追更的存量条目按新键重解析、多出一批停更，故不做（ADR-0027 权衡末条）。由 `JsoupBookParserTest`（搜索/分类含「加载更多」、详情、正文下一页）与 `TocPagerTest`（章节链接、查询串基准、空白、无路径与点段形态）锁住。

### 6.6 书库缓存

`module_find` 的 `LibraryDiskCache` 在 `cacheDir/library_cache` 按书源地址分区，保存书目、写入时间和规则版本。版本由格式、导入时间与规则原文共同决定。同址重导后旧版本无法命中。

`BookSourceRepository` 负责 6 小时有效期、过期先展示后更新与手动强刷。没有发现入口时不展示历史分类。只有当前规则下最新一轮请求可以写回。确认无发现入口时删除缓存，分类存在但书目全空时保留旧缓存。全部分类请求失败时保留已显示的书目，部分失败仍展示成功分类。

## 7. 下载与前台服务

- 从阅读器进入时，预选范围含当前章，最多 50 章，排除已缓存和已排队的章节。手动选择可重新下载已缓存的章节。`ChapterDownloadPlan` 将列表位置映射到持久序号，新增任务超过 500 章才要求二次确认。确认或授权期间队列变化时，剔除新入队的章，已跳过的章即使出队也不补选。
- 下载中心一级列表按书查询队列摘要，缓存覆盖率只读章序号和正文引用。两级页面都按目录位置显示章号，任务仍按持久序号定位。两级页面各自完成当前查询，再合并处理期间的进度更新。切书或返回时取消旧书的选章查询。`DownloadCenterSession` 按任务身份、归属源和章节地址定位进度。暂停状态以 `paused_book` 为准。移除或换源时，旧任务与暂停标记随条目一起删除。
- `DownloadRepository` 批量入队后经 `DownloadService.start(context, intent)` 拉起 `dataSync` 前台服务。启动被拒时保留队列并提示。`onTimeout` 只做快速收尾。
- `DownloadCoordinator` 合并重复启动，先结束旧批次再恢复。清空操作进入仓库写队列，后续启动不能跳过它。服务按最新 `startId` 判断能否停止。
- `DownloadBatch` 在写事务内核对条目和来源，入队再校验章节。`DownloadBatchLoop` 区分完成、仅剩按书暂停和批次中断。`DownloadRunner` 复用网络正文读取，在登记共享加载后、查源前复核任务。重试耗尽后按此时磁盘上的可读副本区分保留与跳过，再出队。暂停保留任务。撤销或被替换的任务不计入结果。

## 8. 阅读器

- `readerEntry` 在首次创建和 `onNewIntent` 消费入口。配置变化复用 ViewModel。进程重建按条目身份和小型位置快照回读书架，未入架试读或条目已更换时提示重新打开。`BookReadViewModel` 为每次打开分配独立任务，旧任务的导航与失败结果不得影响当前书。
- `ReaderSession` 持有书架、目录和当前位置。读章前先确定书和章节，再在后台读取正文并构造展示文本。入架、换源和追更采用持久化后的实际条目。试读入架优先保存最后显示的正文位置，待重试目标单独保留。恢复章节不可读时可重试或另选章节，网络书也可换源。下载只在确认入架后打开。
- 横向翻页与跨章滚屏共用 `ReaderPagination` 的实测分块和章内屏号。`ChapterLayoutCache` 按实际正文、宽度和字体参数复用排版。重排时翻页按最新位置重新定位，换书则丢弃旧结果。正文强刷只在新内容核验通过后替换文件与缓存。
- `ReaderBrightness` 按 0..255 存储手动亮度。窗口取 0..1，面板按同一比例显示百分比。跟随系统时保留手动值，每次进入阅读器都恢复当前模式。
- `ReaderBottomBar` 只在拖动期间预览章号。松手和无障碍调节都按预览章号选章，由宿主核对当前目录后跳转。亮度、字体和翻页设置可在小窗口内滚动。
- **导航控制面收在 `ReaderNavigation`**：路由判据只有 `ReaderTurnMode`（页面从设置快照读 `turnModeIndex` 作初始模式并驱动重组；切换回调里先 `setMode` 同步判据，再由快照推进触发重组），两个控制器都实现 `ReaderTurnController` 并退化为它的适配器；`gotoPage`（内部委托 `setPosition`）、音量键、换源后的换算都走 `setPosition`/`turnNext`/`turnPrev`，**只驱动当前模式的控制器**；冷启动与重分页另走 `converge`，把另一侧的落点一并预热上（`reportProgress = false`）——另一侧不预热就带着「章号 0」的初值躺着，换模式后新容器成形的那一帧落点是错的，而让它报进度会用另一种模式的屏号盖掉当前进度。两个控制器共用同一份 `onProgress`。`ReaderNavigationTest` 锁模式路由、两档定位与单进度出口。
- **预热侧不补报，当前模式先报可解释的落点**：预热侧（`reportProgress = false`）的探测块加载完成也不得补报；滚屏侧在块数未知时先报目标页码（BEGIN 归一为 0、END 暂报哨兵），块数落定后补报真实块号；翻页侧按页键报目标页码/哨兵，不在加载完成时补报。否则未显示侧会回写旧页，慢加载中退出会把解析不出的 0 落库。`ReaderScrollControllerTest` 锁「预热加载完成不报进度」与「块数未知不报 0」。
- **视口变化**：字号或窗口改变后按实测尺寸重新分页，优先用当前正文锚点定位。翻页模式切换时在点击处记下旧行数，等新容器报告尺寸再换算。
- **块高一律取排版实测值**（`ReaderTypesetter.measureBlock`），不得用「行数 × 行高」心算；两种模式的正文视口高度不同（滚屏块内不含标题行），故 `pageLineCount` 不同，切换时按**行号**换算落点（`ReaderPagination.convertPageIndex`）。页面上的跳转一律走 `gotoPage`（内部按当前方式路由到对应控制器）——直接调某一个控制器在另一种方式下不报错、只静默失效。
- 滚屏连续列表的三条硬约束：
  - **item 必须带稳定且全局唯一的 key，且 key 只由 `(章, 块)` 构成、不含扁平序号**（LazyColumn 靠 key 在「锚点上方插入 item」时保住画面，而扁平序号会随插入整体平移；重复 key 会锚到另一项、位置静默跳变）。
  - 锚点和待执行的跳转都保留 `(章, 块)`，容器执行时才换算列表序号，避免上方章节展开后跳错位置。
  - **单次上方插入不超过约 100 项**（平台的 key→index 映射只索引锚点附近一个窗口，超窗即锚定失败且不自愈）。
- 滚屏控制器分开记录导航目标和列表确认的可见项。按键滚动时即使目标已预取，列表确认之前仍沿用最后显示的正文。滚动停止后按实际位置校正导航目标。滚到底且末块完整显示时，上一块露出的余边不影响末块定位。单块末章的标题与正文都完整可见时，上一屏直接回到前章。
- 只在 `onPause` 保存最后显示的正文位置，未入架时不落库。请求按离页顺序提交，退出时给已发起的写入有限收尾时间。`ReaderResumeStore` 记录未结束的阅读，正常退出只清除对应条目的标记。冷启动与进程恢复都核对 `entryId`，见 [ADR-0070](adr/0070-reader-entry-recovery.md)。

## 9. 本地书导入

- `LocalImportCoordinator` 负责扫描导入和书库恢复，重复项的选择只对当前提示有效。外部打开经 `BookImportRepository` 直接导入，三个入口共用 `LocalBookImporter`。重开同一原件与从书架打开共用正文锚点恢复逻辑。扫描、匹配与恢复条件见[本地书导入规格](specs/local-book-import-design.md)。
- `ImportScanner` 判断扫描资格。`BookGroupDao.findImportMatches` 按主评论键联查书架与元数据，一次读出弹窗所需内容和条目身份。`ImportDuplicateState.Detected` 提供可选操作，导入页与书库恢复共用这份判据（[ADR-0048](adr/0048-single-owner-derivation-extraction.md)）。
- 新书入架后才处理旧书。覆盖在每本书的移除事务中复核条目并转移关联键。补章要求目标为本地书且章名序列是来源的前缀，追加索引从现有最大序号加一。
- 所需正文不全时保留两本，不能创建空章。相同原件可修复缺章。暂存、提交、清理和启动对账共用变更锁，移除事件在数据库提交后发布。
- `BookStore` 从 `note_url` 派生 `filesDir/books` 下的单段目录。新章名使用 ASCII 数字，旧章兼容原语言数字。网络正文的内存和文件键还含书源与章节引用。整书覆盖率按匹配的非空文件快速统计。单章读取与下载严格解码 UTF-8，清洗后至少有一段正文才可用。新章仍按原文存储，替换文件与淘汰该章的旧内存副本在同一临界区完成。
- 在架旧书只对首次追加前的章节回读序号缓存。新章即使复用了旧序号，也必须按书源和正文引用查找。试读或重入架时无法确认旧文件归属，需要重新下载。相同章节的并发加载共享结果。替换文件时保留发布者自身的内存加载，其他在途读取不得写回旧内容。普通抓取被强刷取代时，等强刷交付新版或回读已发布的副本。预读取消后，等待读者可以接手加载。删书会撤销尚未执行的重试，清除残留的内存读取。

## 10. 缓存管理

`CacheModel` 只清理 `cacheDir`，图片、临时文件和其他目录共用一套分类规则。清理期间忽略重复请求，结束后重算占用并报告未清完的情况。书籍内容单列册数与大小，只能从书架移除。

## 11. 共享 UI

跨模块 Compose 组件归 `lib_book_common` 的 `com.ebook.common.ui`，包括 `CommonUiTokens`、`CommonCard`、`CommonListItem`、`InfoChip`、`BookCover`、`Avatar` 和 `EmptyState`。字号走 Material typography，默认图与组件同模块。

- 章节评论和我的评论共用 `CommentFeed` 与 `CommentList`。同一次登录内按 ID 去重、按时间排序。首屏加载失败只在列表区显示原因和重试入口。已有评论时刷新失败保留列表，追加失败可重试原页。写入后补刷失败时暂停自动分页，手动重试从首页开始。校准页核对原书架快照和登录身份后迁移本人作品评论，历史章评通过关联键读取。详见[公开评论协议](specs/comment-api-contract.md)。
- **「三行书条目」这一族**（`BookItemLayout` 常量 + `BookItemFrame` 外壳 + `BookItemMetaRow` 底行）由找书条目与书架条目共用，谁都不该在模块里另起一份同构实现。
- **空态与「取不到内容」的失败态一律走 `EmptyState`**（图标由调用方模块给，共享库依赖不到 iconsExtended）；`lib_common` 的 `NoDataView` 位图插画本仓刻意不用。
- **共享件上浮两步走**：迭代中发现明显的跨模块共性（域无关的工具函数、通用组件等），优先抽到 `lib_book_common` 消除重复；等同类共性积累到能组成完整、通用的功能集时，再整体推荐迁入外部库 `lib_common`（`FileTree.treeSize` 即此类待迁移候选）。

## 12. 启动、路由、版本检查与权限

### 12.1 启动与路由

跨模块打开详情用 `BookDetailRoute`。书架详情、校准和下载选章都用 `entry_id` 定位，回查完整地址后再核对条目身份。搜索、书城和同步页传带书源的轻量预览。参数随 Intent 恢复，完整书籍和目录由详情页加载。

欢迎页按同一截止时间更新进度和跳转，旋转重建沿用剩余时间，跳过立即结束倒计时。

**TheRouter 的路由表是异步加载的**（`RouteMapKt.asyncInitRouteMap` 走 `TheRouterThreadPool`），启动期用 `matchRouteMap` 探测会把「还没加载完」误判成「没有这条路由」而静默跳过。需要「路由不可用时降级」就用 `createIntent(ctx)` 拿 Intent、判 `component` 非空后自己 `startActivity`，并在启动业务页之前先把主页垫进栈（否则页面起不来时用户停在一片空白）；`navigation()` 不给「是否落地」的反馈，凡是要区分成败的启动期跳转都别用它。

### 12.2 版本更新检查

`module_me` 的 `ReleaseRepository` 选用首个版本可解析的发布并筛选可用的 HTTPS 安装包链接。`lib_ebook_api` 的 `@Named("release")` 只发匿名 HTTPS 请求。`ReleaseCheckController` 合并并发检查，关窗丢弃迟到结果。`ReleaseStateStore` 只在版本可比较时记录成功时间。角标由安装版本和上次获取的标签派生，见 [ADR-0021](adr/0021-release-update-check-ownership.md)。

### 12.3 权限

`lib_ebook_api` 提供集成和独立运行共用的网络安全配置。服务器与书源由用户运行时提供，无法预列全部 HTTP 主机。账号和书库仅使用已确认的地址且禁用重定向。Android 17 起，需要访问局域网服务器或书源时由用户在服务器地址页主动授权。权限归属和合并核对见 [ADR-0022](adr/0022-manifest-permission-minimization.md)。
