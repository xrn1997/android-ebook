# 架构事实源

> 本文件描述**当前**的模块结构、核心接缝与领域不变量。为什么这样选、放弃了什么见 [`docs/adr/`](adr/)；构建、运行、测试见 [`docs/development.md`](development.md)；术语见 [`CONTEXT.md`](../CONTEXT.md)。
>
> 只写现在时。历史与变更过程不写在这里；需要历史时读 ADR、CHANGELOG 或 git。接线细节（具体调用方式、基类钩子、内部机制）以相关代码与 KDoc 为事实源；本文件只锁稳定结构与不变量。

## 1. 模块与依赖方向

依赖方向：**业务模块 → lib_book_common → lib_book_source → lib_ebook_api / lib_ebook_db**。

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

- **约定插件**：`build-logic/convention/` 提供统一构建配置，插件 ID 以 `xrn1997.` 为前缀。`xrn1997.android.component` 支撑模块化开发：`gradle.properties` 的 `isModule=true` 时功能模块可独立运行，`false`（默认）时作为 library 被 `module_app` 依赖。
- **`isModule` 三条铁律**：提交态必须是 `false`（`true` 时 `module_app` 不依赖任何功能模块，产出空壳 App）；临时单模块独立运行直接改 `gradle.properties`，调试完改回、不提交；不要用 `./gradlew -PisModule=true` 覆盖——命令行 `-P` 会渗进 `settings.gradle.kts` 的 `includeBuild`，让 lib_common 也被套上 application 插件、与它的 library 插件冲突而构建失败。
- **功能模块**依赖 `lib_book_common`，互不依赖；跨模块导航使用 TheRouter，服务经 `provider/` 接口暴露。
- **module_book 按特性分包**：`comments` / `detail` / `download` / `importer` / `reader` / `shelf`；每个特性的页面、ViewModel、计划/策略与对应测试同包（跨屏渲染冒烟仍住 `preview`）。跨特性只走 Intent、路由或明确的跨包调用，不再用根包平铺 + 注释指路。
- **独立运行宿主只有一份实现**：`debug-host/src/debug` 收 `BaseTestApplication`（路径替换/拦截扩展点）、`MockNetworkModule`（User/Comment/Release 全绑 mock）与 `DebugHostActivity`（主题、edge-to-edge、状态栏、双击退出）；约定插件只在 `isModule=true` 时把该目录并入各模块 main source set。各模块 `src/main/test/debug` 只留自己的 `TestApplication` 路由配置、`MainActivity` 首页入口与模块内桩页（如详情桩页、模拟登录页）。
- **跨模块页面**：主 Tab 页面（书架/书城/我的）由 Provider 接口暴露 `@Composable () -> Unit`（非 Fragment），由 module_main 的 NavHost 直接组合；Provider 由 TheRouter 创建（非 Hilt），页面依赖经页面级 `@HiltViewModel` 注入。页面需要宿主提供的能力时，用**可空参数向下传**（宿主知道 Tab 路由、模块内不知道，独立运行态传 null 即降级不渲染），实例是 `IBookProvider.mainBookPage` 的 `onGoBookstore`；不要用 `CompositionLocal` 或另开 TheRouter 路由表达「切 Tab」。
- **MVI**：ViewModel 继承 lib_common 的 `MviViewModel<S, I, E>`，经 Hilt 构造注入（[ADR-0062](adr/0062-adapt-lib-common-mvi-architecture.md)）。
- **响应式编程**：统一 Kotlin Coroutines + Flow（`viewModelScope.launch`、`suspend` 函数）；RxJava3 依赖与代码引用已全部移除，**禁止重新引入**。事件总线是 SharedFlow（`ShelfRepository.bookShelfEvents`，ADR-0004；发布实现是 `BookRepository` 单例，事件面随写条目走、不复制，见 [ADR-0055](adr/0055-book-repository-narrow-faces.md)），已替代 RxBus。
- **Activity 基类**：Compose 业务页面统一继承 lib_common 的 `BaseComposeActivity` / `BaseMviComposeActivity`；例外场景（启动转场、模块独立运行的 test/debug 宿主）不继承基类的，必须自行对齐基类行为（主题、insets/沉浸式状态栏、状态覆盖层），以基类 KDoc 与现有宿主实现为准，禁止裸 `MaterialTheme` 造成配色分裂。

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
- **Application 上不许有 eager `@Inject` 字段**：`:js` 沙箱进程里框架仍会实例化 `Application`（`ActivityThread` 在隔离进程只跳过少数几步、不跳过 `makeApplicationInner`），而进程门写在 `super.onCreate()` **之后**、Hilt 的字段注入发生在 `super.onCreate()` **里面**——加一个注入字段等于把门挪到注入之前，沙箱进程起来即崩，且崩的现场藏在 binder 连接超时里。需要重对象就经 `EntryPointAccessors` 在用到那一刻取（`MyApplication` 的 `ContentStoreEntryPoint`、`BookApplication` 的 `ThemeModeManagerEntryPoint` 同法）。`SPUtil.init(applicationContext)` 也必须在 `:js` 进程门**之后**调用（`BookApplication.requireApplication()` 替代已移除的静态 `BaseApplication.context`）。进程门本身两处都要有：`BookApplication` 与 `MyApplication`（`SandboxProcess.isInIsolatedProcess`），漏一处就是给一个读不到本应用数据目录的进程装配主题与仓库。

### 3.4 无状态根与预览

`@Preview` 只标**无参** `@Composable`、设计期渲染不经 Hilt，故每个屏幕的 UI 收在「不可变状态 + 回调」的无状态根里，状态收集留在有状态外壳（`XxxPage(viewModel = hiltViewModel())` 或 `PageContent()`）；宿主提供的能力（切 Tab、改窗口亮度、FileProvider uri）按 ADR-0041 的口径作可空回调向下传，预览侧传 no-op。约定**向前生效**：新页面照此写，既有页面在它下次被改动时补齐，不一次性追溯改造。

- 预览函数与组件**同文件就近**（`private` 组件因此无需放开可见性；先例是 `module_find` 的 `SearchActivity`）；外层套 `lib_book_common` 的 `ui/preview/AppPreview`。它 `dynamicColor = false`（图要可比）、`darkTheme` 跟随 `isSystemInDarkTheme()`，于是深浅档一律用官方 `@PreviewLightDark` 翻 `uiMode`；要看壁纸取色用 `@PreviewDynamicColors`。
- 样例数据只从 `ui/preview/PreviewSamples` 取（单消费者特性的夹具随特性下沉，见 §9 的 `ImportPreviewSamples`）：条目那层「书架行 → `book_info` → 章节」的嵌套少填一层就画成半截，据此判断布局是错的；各模块的渲染冒烟测试吃**同一份**样例。多形态交给官方 `@PreviewParameter` + `PreviewParameterProvider`（书城 `LibrarySourceState` 四档一次出四张图）。
- **可见性允许时**（根为 `internal`/`public`）每个被预览的屏幕根配一个 Robolectric 渲染用例（配方见 `EmptyStateTest`：`@GraphicsMode(NATIVE)` + `@Config(sdk = [34], qualifiers = …)` + `createAndroidComposeRule<ComponentActivity>()`），锁「组合得出来」与「取值顺序对」——这两类错不崩、不报错，只在渲染时显形。`private` 根测试源集看不见，那一档由预览面板人工确认。
- **阅读器的正文排版层不进预览**：翻页/滚屏正文要吃 `ReadBookActivity` 的窗口旗标与排版实测块高，硬凑可预览等于再造一套假排版器。预览范围止于控制器层（顶/底栏、目录抽屉、亮度/字体面板、各类弹层）。

### 3.5 一次性结论与文案分层

宿主（ViewModel / 控制器）只发**语义结论**，不取字符串资源：结论类型只带语义、数字，以及需要上报的失败档所带的 cause；页面用**不带 `else` 的 `when`** 映射成句子。页面文案优先进 `strings.xml`；通用失败沿用异常自带的用户可读消息，取不到才用资源兜底（这一档不随语言切换）。承载件是各 MVI 宿主的 `UiEffect` 通道（`sendEffect` 发出、`BaseMviComposeActivity.handleEffect` / `CollectSideEffect` 消费；非动态文案亦可用 `UiText.Res`），取代了随 0.5.0 MVI 迁移退场的 `SingleNoticeSlot`（[ADR-0062](adr/0062-adapt-lib-common-mvi-architecture.md)）。

- 采用本约定的宿主：`FindNotice`（搜索页与分类选书页共用 `findNoticeText`）、`BookDetailNotice`、`EditBookNotice`、`DownloadCenterNotice`、阅读器滚屏边界的 `ScrollEdge`。句子只在页面那一处拼，新增一档结论时映射处编译不过。
- 带 cause 的失败档走共享的 `reportFailure(tag, cause, 文案) { ... }`（ADR-0025）：会话过期由它只记日志、不重复提示；无 cause 的固定失败/半成功（`AddShelfFailed` / `RemoveShelfFailed` / `MigrateFailed`）与非失败回显（追加章数、保存成功、启动受限）走 `UiEffect` 或页面 Toast，不进失败上报。
- 约定**前向生效、不追溯**：新宿主与新改动照此写；存量 `context.getString` 在各自下次被改动时迁移。与本约定相关的点名存量（不穷举）：`DownloadRepository.startDownload` 在启动被拒时直接弹 `download_start_restricted`，`ReaderPager` 的同款边界文案仍由翻页控制器直取资源。为什么这样切见 [ADR-0061](adr/0061-semantic-notice-layering.md)。

## 4. 数据与存储

### 4.1 Room 主键与写事务

主键策略是两套：

- **自然键表**（`note_url`/`content_ref`）直接 `OnConflictStrategy.REPLACE` 整行替换。`content_ref` 是内容定位符：本地书存章文件相对路径、网络书存章节 URL。
- **自增键的流水表**（下载队列）主键是自增 `id` 另挂唯一索引，upsert 必须先查回旧行、用 `existing?.id ?: 0L` 回填主键才算**原地覆盖**——传 0 是让 SQLite 分配新行，同唯一索引会撞成「先删后插」（实例见 `DownloadChapterDao.getChapterByUrl` 与 `DownloadRepository.addTasks`）。

**写「一个书架条目」的四张表一律收在同一笔写事务里**（由 `ShelfEntryStore` 的 `add`/`replaceRows`/`appendTailAndRemove` 经 `WriteTransactionRunner` 落地；`BookRepository` 的加书架、换源、导入与智能合并都委托它，事件在事务返回后才发）：逐张提交会留出窗口，让并发读方 `getAllBooksWithDetails` 看到「书架行已在、章节还没写完」的半截条目，而它把「取不到 `book_info`」的行当孤立记录**删掉**——半截状态不只被读到，还会被写实。该不变量由 `ShelfEntryStoreTest` 与 `BookRepositoryTest` 的 `addToShelf 把整个条目收进一次写事务并在提交后才发事件` 在纯 JVM 侧锁住。

- **阅读进度不是新条目**：`saveProgress` 只更新已存在的 `book_shelf` 行的章节、页码、正文位置和最后阅读时间。匹配名和作者由 `updateMatchMeta` 单独更新，事务提交后发 `MatchMetaUpdated` 触发书架重读，即使评论键等价也刷新；未加书架先读不写库（否则会造出没有 `book_info` 的半行，被书架读面带成「在架」并留下孤儿），在阅读器里点加书架时由 `ReaderSession` 用实时位置整笔写入。孤立条目的对账由 `ShelfEntryStore.deleteOrphan` 删四表，不只删 `book_shelf`。
- **「取源建条目」（按 `tag` 取 parser、拉详情与目录）与「新条目必带 `book_info`」的守卫收在单一主人 `ShelfEntryFetcher`**：加书架（`BookShelfManager.addFromSearch`）与换源（`BookRepository.switchSource`）共用它，守卫置于任何写之前（parser 脏返回 = 一行不写）；四表落库仍归 `ShelfEntryStore` 的同一笔写事务（[ADR-0054](adr/0054-shelf-entry-builder-single-owner.md)）。
- **书架仓库按调用方切四个窄面**：`ShelfRepository`（条目读写/进度/换源/书架事件）、`ContentReader`（正文读取）、`ChapterTocSync`（目录重抓与追加）、`CommentKeys`（`book_group` 读并集/写主键/修键），生产注入点只注实际用到的面；四面 `@Binds @Singleton` 到同一个 `BookRepository`，聚合类型只留给测试与启动对账（`reconcileContentStore` 不进任何面）（[ADR-0055](adr/0055-book-repository-narrow-faces.md)）。

### 4.2 Schema 演进

改实体必须接迁移链：version +1、在链上追加紧邻的 `MIGRATION_n_n+1`（不跳版、不删旧迁移）、提交 Room 生成的新 schema JSON；禁止启用 `fallbackToDestructiveMigration`。

v9 的 `book_shelf` 增加 `original_sha256` 和 `progress_ref`、`progress_offset`、`progress_context`，四列可空。遗留条目的章页保留，尚未核实的摘要与位置留空。原件列由导入、显式校验和合并路径维护；阅读器只写进度列。

### 4.3 目录事实源与追更

**目录的单一事实源是 `chapter_list`**：要渲染或写进度一律回读 `ChapterTocSync.getStoredChapters`，不要拿「手上那份目录 + appended」自己拼（`Appended` 只带新增的那几行，够报条数不够拼），基数不保证等于库内行数——差一章的症状是「读至」变空白＋点进去提示章节加载失败、目录还会长出两遍末章。

**只有「本地每一章都还在远端、相对顺序一致」才追加**，分叉一律整笔放弃（章文件按序号命名，序号漂移＝静默读错章）：

- 判定**按 `content_ref` 定位、不按位置逐位比**（本地序号可能有洞＝用户删过章，按位置硬比会让这本书永远判成分叉、再也追不了更）；新索引取 `max(durChapterIndex) + 1`，不用 `size`。
- **远端行自带的序号不可沿用**：那是 parser 按位置写的 `chapters.size`，有洞时直接沿用会让两行撞同一个 index 而不报错（主键是 `content_ref`）。
- **撞主键一律整笔放弃**——`ChapterTocDiff` 会检查算出的 tail：与本地既有 `content_ref` 重合、或 tail 内部自撞即判 `Diverged`，因为整行 REPLACE 撞键不报错、只把既有那一行搬到表尾（序号静默错位），而详情页现在也会落库。
- 追加成功时**不需要失效任何缓存**（既有章的 index 与 contentRef 逐字不变，与 `refreshChapter`／`mergeTailChapters` 的处置不同）。
- **`book_shelf.dur_chapter` 是列表位置**，不是目录的存储形态；`saveProgress` 写库前按行数钳住落点是**第二道**防线，兜今后新长出来的自拼目录（书架行在但 `chapter_list` 为零时它**不出手**——零行没有「最后一行」可钳，提前钳成 0 会把「加书架时目录没抓到、之后靠追更补齐」的进度抹回第一章）。
- **落库前先认归属**：比较书架行的 `tag == 本次解析用的 tag`，跨源浏览同一 `noteUrl` 时手上那份是别家的目录。**这道门有两个入口**：详情页在落库前比（不符跳过落库但仍回读库里那份），阅读器在 `ReaderSession.appendIfAtTail` 追更前比（书架行不存在或 tag 不同即静默跳过，不发网络）。
- **追加的判定与落库收在同一写事务里**（`appendRemoteChapters` 内读-判-写不拆开）：事务外读快照、事务内写的话，并发落进的另一批追更会让 diff 基于旧快照，撞 `content_ref` 的整行 REPLACE 把既有行静默搬到表尾。
- 限频落在 `book_info.final_refresh_data`（`isTocCheckDue` + `BookShelfEntity.REFRESH_TIME`）：**得出结论就写时间戳**（`UpToDate`／`Diverged` 都写，分叉重试无意义），失败一律不写（那是暂时性故障）；写它必须走 `BookInfoDao.setFinalRefreshData` 那条定向 UPDATE，读回整行再 `insert` 是整行 REPLACE，漏填字段会把书名封面静默抹掉。
- `Diverged` 不发事件（库没动），`Appended` 发 `BookShelfEvent.ChaptersUpdated`——加该分支会让 4 个穷举 `when` 的消费方编译失败，一并补齐。

## 5. 认证与会话

- **邮箱为登录主标识**（用户名仅展示用、可重复；注册三步不发 token）。
- **access token 只驻内存不落盘**（lib_common 的 `TokenHolder`），由 `AuthInterceptor` 附加到请求头，且**只对白名单内 host 附加**——第三方站点永远拿不到用户 token；冷启动为空，由首个请求的 A0230 经静默刷新补上。双 token 持久化由 `AndroidUserSessionManager` 负责（**密码不落盘**），会话生命周期各时点同步 `TokenHolder`。
- **A0230 过期由网络层收口**：单飞静默刷新 → 成功重放一次原请求；刷新失败发会话过期事件全局处置（清会话 + 提示 + 跳登录）。调用方对会话过期**一律经 `lib_book_common` 的 `reportFailure` 上报**（其内部只记日志、不重复提示），**不要再手写 `isSessionExpiredHandled` 分支**。
- **账号接口按调用方切四个窄面，信封只在缝内消化一次**（[ADR-0059](adr/0059-account-faces-envelope-in-seam.md)）：`AccountSignIn`（登录 / 注册发码 / 注册 / 登出）、`AccountPassword`（已登录改密 + 找回密码）、`AccountProfile`（`updateMe` + `uploadAvatar`，收**字节 + 文件名**，multipart 字段名归适配器）、`SessionRefresh`（`refreshToken`）——`UserRepository` 注前两面、`ModifyRepository` 只注资料面、`SessionTokenRefresher` 只注刷新面；四面各一条 `@Binds @Singleton` 指向同一个实现（真实 `UserNetwork` / mock `UserNetworkTest`），聚合的宽接口已删除，没有留一条绑定。`lib_ebook_api` 的 `UserEnvelope.kt` 是账号域**唯一**读 `RespDTO` 的地方：三面回 `Result<载荷>`（业务码仍翻成 `ApiException`，A0230 处置不变），成功码却没载荷是一档独立的 `MissingPayloadException`（不带文案，页面用 `missingPayloadAs` 给自己的那句）；回执型端点的 `data: null` 是正常形态，折成成功。**刷新面是唯一不回 `Result` 的**：回密封的 `TokenRefresh`（`Rotated` / `Rejected` / `NotEstablished`——服务端明确拒绝与「本次没能把请求成立」是两档，不许合成一句「刷新被拒」；对本层的处置同为「没有新凭证」），因为它必须绕开 `safeApiCall`（刷新自身失败再进那条管道就是死循环，ADR-0010）。`SessionTokenRefresher` 因此以 `Lazy<SessionRefresh>` 取面——刷新面与网络适配器是同一个单例，构造期直连成环。
- **不同信任域各用各的客户端**：书源请求（第三方网站）走 `@Named("source")` 纯净客户端、版本检查走 `@Named("release")`，均**不得携带 token**；服务端载荷为蛇形命名，DTO 边界翻译用逐字段 `@SerialName`，不开全局命名策略。
- ebook-server 基址的唯一读取口是 `lib_ebook_api` 的 `ServerAddressStore`：应用**不内置服务器地址**（构建期不注入主机值，[ADR-0053](adr/0053-no-builtin-server-address.md)），用户在「设置 → 服务器地址」自行配置并持久化，未配置时服务端调用以 `ServerAddressNotConfiguredException` 快速失败、阅读/书源/下载不受影响；**重启后生效**（Retrofit 基址与 token 白名单都读 store 构造时冻结的进程快照 `effective()`，不读 SP 现值——读现值时「谁先被注入」会决定结果，两者能分到两个主机上；不做热切换），**换址/清除配置即清会话**——旧服务器的 refresh token 不得发往新主机；`save`/`reset` 以 `commit()` 返回值为准（失败不推进配置面、不清会话，UI 提示重试），并在同一笔 commit 落 `session_reset_pending` 标记。应用启动时在首个请求发出前先清会话再清标记；清会话落盘失败或抛异常时标记保留、下次启动重试，异常不阻断启动（覆盖协程取消、进程被杀与重启前重新登录）。基址只含 http(s) + 主机 + 端口，不带路径与凭据；非回环 http 地址在服务器地址页提示明文风险，设置行只显示「未配置/自定义」状态、不显示地址值（[ADR-0052](adr/0052-runtime-server-address-override.md)）。**本地调试地址**：Android 17（targetSdk 37）起 `10.0.0.0/8`、`192.168.0.0/16` 等算「本地网络」，访问需 `ACCESS_LOCAL_NETWORK` 运行时权限；本项目不申请该权限，真机/模拟器连本机后端一律用 `adb reverse tcp:9090 tcp:9090` 后在 App 内把服务器地址填 `127.0.0.1:9090`（回环不属本地网络），或直接用公网 IP。
- **发码倒计时只有一个主人**：注册发码与忘记密码发码共用 `module_login` 的 `CodeResendCountdown`（internal），60 秒窗口对齐服务端频控（A0241）；`start(scope)` 同步置 60 再逐秒递减，重启先取消旧任务，状态留在 ViewModel 侧使旋转不丢。两个 VM 只转发 `codeCountdown`，不各写递减循环（[ADR-0061](adr/0061-semantic-notice-layering.md)）。
- **用户会话有三处镜像**（① `user_session` SP 文件；② `spUtils` 的 `SP_IS_LOGIN` 等兼容键；③ `ProfileRepository` 的内存 StateFlow，装着昵称/头像供「我的」页渲染）。**清会话一律只调 `userSessionManager.clearSession()`**，三处由它内部一并覆盖；**禁止调用方自行「成对」补调 `ProfileRepository` 的清理方法**——旧约定是 SP 镜像尚未收进 `clearSession()` 时的写法，如今既多余、又会掩盖真正容易漏的内存镜像。「清完即走」的调用点（登出/改密/会话过期/调试宿主）走挂起出口 `userSessionManager.endSession()`——它在接口内包好「IO 派发 + NonCancellable + 落盘失败只记日志」三条契约（[ADR-0056](adr/0056-session-end-suspend-exit.md)）；需要布尔返回值门控的换址/清除配置与启动兜底仍直调 `clearSession()`。

### 5.1 自建书库

- 真实版 `LibraryNetwork` 通过 `RetrofitBuilder.libraryRetrofit` 复用认证、会话刷新与连接池，关闭请求体日志和重定向。规则、专用密码及原件走自建实例连接。第三方书源请求继续走受控出口。`MockLibrarySync` 提供进程内模拟书库。协议见[同步书库](specs/library-sync-v1.md)，取舍见 [ADR-0063](adr/0063-optional-library-sync.md)。
- 设置入口经 TheRouter 分发。`module_find` 的 `SourceSyncPlan` 对比来源、修订与本机状态，借用 `SourceImportPlan` 预览和写入。原生规则用当前解析模型序列化，脚本保留原文。设备的启停、默认源和排序偏好不作为独立协议字段。历史恢复将选定内容按当前修订重新提交。删除服务器书源需要当前修订号，引用未解除时拒绝删除。
- `module_book` 的 `LibraryFiles` 使用系统文档选择器读写原件。下载校验后复用 `LocalImportCoordinator`，与本机导入共享互斥入口、判重和处置顺序。书库的处置回调仅随本次恢复挂起，不能消费本机批次的处置。文件键命中时先核对原件，已补章的条目不被覆盖。网络版按来源进入详情页。书库讨论、授权名单、撤权和服务器书籍删除由 `LibrarySyncViewModel` 管理。控件按 `owned` 展示，最终权限由服务端裁定。
- `LibraryProgressViewModel` 按账号和书籍 ID 展示私有进度。执行确认前复读服务器书目、位置与对应的本机条目，旧快照失效。`ChapterPosition` 校验版本和章节，`ReaderResume` 经进程内暂存区交给阅读器，详情见 [ADR-0064](adr/0064-library-reading-position.md)。
- `module_me` 的 `LibraryAccessViewModel` 管理只读凭据与 ZIP 导出。凭据只在创建弹窗展示，关闭或更换账号即清除。导出先验证缓存归档，再复制到用户选择的文件。进度与原件等数据只随用户操作交换。

## 6. 书源与内容获取

### 6.1 清单、默认源与搜索

- 应用**不内置任何书源**，也没有首启 seeding；`book_source` 表是书源清单的**唯一**事实源，表里每一行都由用户导入，任何一条源都可删、可禁用、可设默认。适配新网站优先改用户导入的 JSON 规则，而不是硬编码选择器。
- **多书源共存**：每本书按 `tag` 绑定归属书源，解析一律跟书走——书架/详情/下载取 `entity.tag`、正文取 `BookLocation.sourceUrl`，最终都经 `SourceResolver.resolveSource(url)` 拿源；生产调用点统一走 `parserOrThrow`，四档只在那里翻译一次（正文入口的本地/空白前置短路见 [ADR-0045](adr/0045-source-binding-typed-result.md) 的「边界」）。取源结果是密封的 `SourceBinding` 四档（Local / Found / Missing / Broken）；`getParserFor` 只剩 deprecated 适配，生产路径不得新增调用。`requireParser()` / `currentParser` 已删除且**不得重新引入**：按全局默认源去解另一站点的书不会闪退，只会拉回不相干的内容。
- 书城与「新加的书绑哪个源」都由 `SourceCatalog.observeDefaultSource()` 给出（默认源每次由 `defaultFromRows(Room 行)` 现算，SP 只记「用户上次主动选了哪个」；载体是格式中立的 `SourceDefinition`，脚本行同样可成为默认源；无启用源时发 null，页面进引导态）。**同步读面已无任何出口**，别为了「首帧不空白」重新修一条。
- 搜索用 `SourceResolver.searchAcross(keyword, page, skipSourceUrls)`——「哪些源已到底」只有调用方知道，故由调用方每轮带进来（Manager 不持有搜索会话状态）。原生搜索的传输失败也**上抛**，由 `searchAcross` 收敛成该源的 `SourceFailed`（为什么不能吞成空列表，见规格 §12「失败要如实报」）。
- 聚合搜索的**轮次协议住在 `module_find` 的 `AggregationSession`**：关键词、每源游标、已结束源集、已见 noteUrl 集（全局按 `noteUrl` 去重的唯一主人）、软 404 的「还有更多但零新增即到底」判据、本轮进度与「全部源失败」都只在那一处算。`searchAcross` 不持有任何搜索会话状态（[ADR-0016](adr/0016-multi-book-source-architecture.md) 决策 6）；`SearchViewModel` 不自持这些状态，只把聚合事件翻译成会话调用，并向页面给出列表、历史、书架标记与覆盖层状态。协议由 `AggregationSessionTest` 锁住，接线由 `SearchViewModelTest` 锁住（[ADR-0048](adr/0048-single-owner-derivation-extraction.md)）。
- **搜索结果里的「已加书架」标记由 `BookShelfManager` 单点持有**：它维护书架快照（`shelves`）、幂等地应用 `BookShelfEvent`，并据此给结果列表打标记；页面只把事件应用到自己的列表（纯函数 `List<SearchBookEntity>.applying`，无关事件返回同一实例以跳过回写），不再各自维护一份书架副本。书架写路径仍归 `BookRepository`（§4.1），两者不是同一个主人。
- **默认源的 parser 与其它源同构**（一样进 LRU）：覆盖规则只需一次 `evictParser`。书城页面判据是 `LibraryViewModel.sourceState` 四档：首帧是 `Unknown`（默认源由 Room 现算，页面那一刻还没有结论 → **整片留空**，既不画引导语也不画半截切换器），「一条源都没有」与「有源但当前源解析不出来」两句话各走各的——把后者并进前者会把用户支去启用那条本就坏掉的源。零源空态另有「去导入书源」入口，路由到 `module_find` 自己的书源管理页（`KeyCode.Find.BOOK_SOURCE_PATH`）；该页与书城同模块，独立运行同样可达，不再需要占位宿主。
- **书源接口按调用方分四面**：`SourceResolver`（取 parser、聚合搜索、分类入口）、`SourceCatalog`（清单/默认源订阅、格式查询）、`SourceAdmin`（增删、启停、设默认）、`SourceCodec`（JSON 导入导出）。解析/搜索/分类路径只注入 `SourceResolver`，书城注入 `SourceCatalog` + `SourceAdmin`，设置页注入 `SourceCatalog`，书源管理页另加 `SourceAdmin`/`SourceCodec`；`BookSourceManager` 是四者的聚合类型，只留给需要整张面的测试，生产代码不注入它。Hilt 把四个窄面各自 `@Binds @Singleton` 到同一个 `BookSourceManagerImpl`，聚合类型没有注入绑定（[ADR-0047](adr/0047-book-source-surface-split.md)）。
- **书源管理面住在 `module_find`**：页面、ViewModel、结构校验器与测试同住 `com.ebook.find.booksource`，路由是 `KeyCode.Find.BOOK_SOURCE_PATH`；设置页经 TheRouter 进入，书城零源引导同模块直达。导入解析（切条目、判出身、解码、校验、覆盖判定）与落库（分流写面、统计成功/覆盖/失败）收在 `SourceImportPlan`，ViewModel 只持状态并转发语义提示（[ADR-0051](adr/0051-book-source-management-lives-in-module-find.md)）。`module_me` 独立运行时 `module_find` 不在依赖图里，设置页按 `matchRouteMap` 探测路由并整行不渲染书源入口——不留点了没反应的假入口。
- 新增/改动书源面的成员要同步测试替身——具名替身 `FakeBookSourceManager` 在 `lib_book_common` 与 `module_find` 各一份，其余是 `module_find`/`module_book` 测试文件里的内联实现；替身只实现测试实际调用的那一面（或几面），未实现的成员照旧抛异常。改完接口把四个面的实现类型各搜一遍。

### 6.2 脚本书源与解析层

- `book_source.format` 列值是小写 `native`/`script`，读写一律取 `SourceFormat.raw`——拿枚举 `name` 当列值不报错也不闪退，只会让脚本行静默按原生规则解。
- 两种格式同表共存时，各读面按 `book_source.format` 分路：规则类型化读面 `getAllSources` 经 `toRule` 只认原生行；默认源回落走 `defaultFromRows`（`toItem` 选行、`toDefinition` 构造），不经过 `toRule` 的格式门，两种出身都可承载——脚本行同样可被立为默认源（`toDefinition` 的 native 分支内部仍复用 `toRule` 解码）；`observeSources()` 则必须继续带出脚本行（管理页要看得见、能禁用、能删）——三处口径本就不同，不要「统一」。
- `resolveSource` 对脚本行**永不返回 Missing/Broken、也不在取 parser 时抛**（`ScriptRuleSet.load` 惰性到首次求值才跑，坏 JSON 在那里抛类型化 `ScriptRuleParseException`）；`Missing`（没有这行）与 `Broken`（原生坏行）在 UI 上可给同一句提示，但日志必须分开。脚本失败层级已 public（ADR-0046），`lib_book_common` 可按类型处置（正文路径当前仍原样上抛）；**不得**把「这条规则解不动」折叠成「这条源已失效」。构造期抛则会在缓存锁内炸出未预期异常。
- 跨模块可见性：Kotlin `internal` 只在同模块（含同模块测试源集）可见，依赖方的 test source set 不是 friend module，故 `ChapterPageMatcher` 与 `ScriptBookParser` 的生产构造都是 public——上浮解析器时不要顺手收窄，且解析器测试必须与实现放在同一模块。`JsoupBookParser.rule` 是 internal：正文抓取已不读它（见下条），对外没有别的跨模块消费者，「缓存换成新行」由测试断言实例更换即可。
- `JsoupSourceReader` 住在 `lib_book_common`、**不随解析器迁走**：它依赖 `BookStore`/`ChapterReader`/`SourceResolver`，搬去 `lib_book_source` 就是一个 Gradle 环。它也不再需要 `OkHttpClient`：抓取在解析器一侧完成。
- **取文接缝 `BookContentParser` 由两种出身共用**：原生 `JsoupBookParser.fetchChapterText`（PageWalker + 同章分页判定 + 清理规则）与脚本解析器都实现它；`JsoupSourceReader` 只认这一面，把「取到文本之后」的存储策略（空正文不落盘、`\n` 切段、缩进归 `TextNormalizer`）写一份。error mode **不合并**（[ADR-0046](adr/0046-script-failure-hierarchy-public.md)）：原生把抓取失败裹成「章节内容解析失败」，脚本把类型化异常原样上抛。原生取文由 `JsoupBookParserTest` 用带拦截器的 OkHttpClient 在纯 JVM 下锁住（[ADR-0050](adr/0050-content-parser-seam-parity.md)）。
- 声明式求值链路全线接页面：`ScriptBookParser` 实现 `BookParser` 五面（搜索/详情/目录/发现分类/书库首屏）与 `BookContentParser` 取文接缝——聚合搜索候选含脚本行、正文读取走同一取文接缝、脚本源可搜索可加书架可全链路阅读。
- 脚本 URL 的关键词 `{{key}}` 按表单百分号编码；目录/正文翻页判据（零新增/回环/上限）与原生同套，但**不移植** `ChapterPageMatcher`。
- **书城接线**：默认源载体是密封 `SourceDefinition`（Native 带规则、Script 带原文+实体列展示信息），两种出身都可承载；现算与写路径收敛共用 `defaultFromRows` 一处（条目面、不筛格式），`observeDefaultSource()` 是唯一出口；`LibraryViewModel.sources` 放开 format 过滤（切换器候选 = 启用行）；分类入口经 `SourceResolver.getExploreEntries`（原生 kinds / 脚本 exploreUrl 条目，url 承载规则串，`ScriptExplore` 是唯一公开门面）；书城首屏（`fetchLibraryData`）与分类入口是同一份发现数据的两个读面——**两条都先看 `enabledExplore`**，关闭时给空清单/空实体且不发发现请求。分类页取数（`getKindBook`）**不**在解析器内重复判这一位：入口不渲染就是收口，若将来出现绕过胶囊的深链或重试面，得在那条链路上补判。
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

- 取文按选项 charset **显式字节解码**（`bytes()` 取回再 `String(bytes, charset)`）；走 `body.string()` 会吃掉 `@Named("source")` 客户端 `EncodingInterceptor` 强改的 UTF-8，让 gbk 站全部乱码。
- 相对落位复用 `TocPageUrl.join` 三形态语义（空白不落位；基准查询串/片段先剥掉再算目录；`http(s)://` 大小写都认；**不做点段折叠**）；`ListPageUrl` 的首页裁剪**绝不**用于脚本 URL——对算好的 URL 再裁一次会裁掉真实页码段。
- JSONPath 切片是标准半开方言（end 排他），与链式索引的闭区间分属两个语法域，不得互推；过滤器 `[?(…)]` 按不支持拒绝。

### 6.4 JS 沙箱

沙箱执行器是本仓首个 C++ 模块：`third_party/quickjs/` vendored + `lib_book_source/src/main/cpp/`，经 build-logic 的 `xrn1997.android.native` 约定插件编译。含 JS 的规则段（`@js:`/`<js>`/`js`/`bodyJs`/`init` 的 JS 分支）交沙箱执行器求值；只有**没装配执行器**的路径仍抛 `JsEvaluationPendingException`。

- **永不在主线程调沙箱**——脚本回调要回主进程，主线程调过去就是等自己；执行器客户端有主线程守卫。改它之前先想清楚回调线程模型（`HostHandler.handle` 同步、transport 是 suspend，靠 binder 线程池上 `runBlocking` 接起来）。
- **未装配执行器与执行失败是两件事**：`ctx.js == null` 抛 `JsEvaluationPendingException`（消息片段「需脚本沙箱执行器」被 `SandboxScriptJsTest` 断言，改消息会红它；`JsoupSourceReader` 侧只把类型化异常原样透出、不解析这句话）；真跑了而失败抛 `JsExecutionFailedException` 带内核原文（唯一回落口是后位 `@js:` 解引用未提供绑定时的窄例外，见规格 §9）。把两者合并成「该源已失效」会把用户支去重导一条好源。
- 沙箱外呼与取文的客户端同出 `SourceNetworkExit` 一个派生点（ADR-0058）：沙箱那路挂 `GuardedDns` 与 `SourceHostAllowlist`（host 白名单从源规则原文导出）——自己 new 一个 OkHttpClient 就等于绕过私网拒绝与白名单；取文那路（含 URL 选项 `js` 改写出的地址）首合并为等价派生，**不带**守门判定、同样永不附凭证（LAN/IP 直连源要能继续用，私网收紧另立决策）。base 一律是 `@Named("source")` 纯净客户端。
- Hilt 装配在 `lib_book_common`（`lib_book_source` 无 Hilt/KSP），`JsSandboxHost`/`HostCallbackRouter` 为此上浮 public：`provideJsSandboxHost` 里转子必须**先建、再传进客户端**，两边不是同一个对象时每条回调都报「主进程没有正在进行的脚本任务」；这一条 JVM 测锁不住、只有装机能验。

### 6.5 分页与正文跟进

- **逐页走**的机制收在 `PageWalker`（回环守卫、页数/条目上限、可选「零新增即停」）；四条链路只注入「下一页怎么算、何时停」。原生正文仍用 `ChapterPageMatcher`、脚本仍用 `ScriptPageChain`，判定函数**不合并**（规格 §7.3/§12），`PageWalkerTest` 锁机制，各链测试锁语义。
- 正文分页跟进（多页拼接）的判定基准是**目录页给出的原始章节 URL**（不对入口剥后缀），只对「下一页」候选链接剥一次分页后缀再比。对入口也剥离会让「章节号写在连字符后」的站点剥后同形而**串章**（一路跟进后续章节直到页数上限，正文错乱 + 数十次冗余请求）；「第 1 页也带后缀」的站点与此结构同形、无法靠 URL 区分，取舍是**宁漏页不串章**。边界形态由 `ChapterPageMatcherTest` 锁死。
- 列表分页（分类页/搜索页 URL 模板）的模板**必须带 `{{page}}`**，否则「加载更多」每页都在请求同一个首页；页码换算与渲染统一走 `JsoupBookParser` 的 `ListPageUrl`（它把以 `/{{page}}` 结尾的模板在首页裁掉页码段——裸路径首页 `/xuanhuan/1` 是 404），取首页也必须经它。判「到底」不能只看空页：**越界页会以 HTTP 200 重复返回首页书目**（软 404），追加页一律按 `noteUrl` 去重、无新条目即置 `hasMore=false`——列表页以 `noteUrl` 作 item key，重复条目直接抛异常。形态由 `ListPageUrlTest` 与 `BookPageMergeTest` 锁死。
- **列表页的翻页游标、在途闸门与刷新/加载状态由 `lib_common` 的 `PaginationController` 与 `RefreshController` 收口**（[ADR-0062](adr/0062-adapt-lib-common-mvi-architecture.md) 取代 [ADR-0057](adr/0057-page-session-pagination-single-owner.md)）。书评区（`BookCommentsViewModel`，`PaginationController(initialPage = 1)`）与分类选书（`ChoiceBookViewModel`）各自持有一组控制器，只把「到底」判据算成 `hasMore` boolean 交给控制器（书评区 = 服务端 `page.hasMore`、分类页 = `mergeBookPage` 非 null）；`SearchViewModel` 与 `LibraryViewModel` 同切 `RefreshController`（其中 `SearchViewModel` 的首轮/换词经 `requestRefresh` 起轮、结束时用 `finishRefreshSuccess(...)` 收尾）。接线由纯 JVM 的 `BookCommentsViewModelTest` 与（仍用 Robolectric 跑真实 IO 轮询的）`ChoiceBookViewModelTest` 锁住；两个纯合并函数（`mergeCommentPage`/`mergeBookPage`）留在宿主不动。
- **页内相对链接一律按当前页落位**：原生五面（搜索结果页、分类列表页含「加载更多」、详情页、目录页、正文章页）都以**本次请求的那一页**为基准，语义的事实源是规格 §6.5；基准为何归当前页、以及存量条目 `content_ref` 从此对不上而停更的后果见 [ADR-0027](adr/0027-source-pagination-boundary.md)。URL **规则串**（`searchUrl`/`discoverUrl`）此刻没有「当前页」，非绝对形态按源根拼（`BookSourceNetwork.absoluteUrl`），但形态判据与 join 前三条对齐。**点段折叠不做**：`../x.html` 按拼接原样保留，请求侧 `HttpUrl` 归一化后页面取得到，代价是 `content_ref` 存未归一串——补折叠会让当前正常追更的存量条目按新键重解析、多出一批停更，故不做（ADR-0027 权衡末条）。由 `JsoupBookParserTest`（搜索/分类含「加载更多」、详情、正文下一页）与 `TocPagerTest`（章节链接、查询串基准、空白、无路径与点段形态）锁住。

### 6.6 书库缓存

书库缓存是 cacheDir 文件版：key 只能由 `libraryCacheKey(sourceUrl)` 生成、文件名取其 MD5，读与写都收在 `lib_book_common` 的 `LibraryDiskCache` 一处——各处各拼一次字符串稍有差别就变成「写完永远读不到」，表现为每次进书城都在重拉网络而功能上看不出毛病。

**缓存策略（TTL 6 小时、进页 SWR、下拉强刷 `LibraryLoadPolicy`）住 `module_find` 的 `BookSourceRepository`，解析器不碰缓存**（`BookParser.fetchLibraryData()` 纯网络解析）——把策略写回解析器是旧病根，那会让「下拉刷新」再被缓存命中吞掉。

**无发现入口时缓存不是有效加速件**：`getLibraryData` 在发缓存前用 `getExploreEntries` 预检，为空（`enabledExplore=false` 或未配置分类）就删缓存并发空实体；网络结果 `kindBooks == null` 时也删缓存。`LibraryViewModel` 把空实体当成功形态清空列表，否则用户重新导入一条关闭发现的源后会留下「分类胶囊已消失、旧区块还在」的半关状态。预检本身失败（如脚本 JSON 坏）不冒充「无入口」，仍按原缓存/解析器路径处置。`BookSourceRepositoryLibraryCacheTest`、`LibraryViewModelTest` 与 `LibraryDiskCacheTest` 锁这三处。

## 7. 下载与前台服务

下载特性在文件树上同样是一个包：`module_book/download` 收选章 UI、选择计划、下载中心页面/ViewModel、`DownloadService` 与队列策略；阅读器只经 Intent/明确调用跨入，不再把选章面板与计划散落在 `reader` 包。

`DownloadService` 声明为 `foregroundServiceType="dataSync"`，两参 `startForeground(id, notification)` 合法且足够（`MissingForegroundServiceTypeException` 只在 manifest 未声明类型时抛）——不存在「必须改成三参调用」的问题。targetSdk 35+ 的实践约束（dataSync 6 小时/24h 配额、配额用尽或应用后台时启动被拒）见 ADR-0018。

- **拉起服务一律走 `DownloadService.start(context, intent)`**（返回 false 即需提示用户），禁止在页面/ViewModel 里直接调 `ContextCompat.startForegroundService`。
- **发起下载先入库再拉服务**（统一经 `DownloadRepository.startDownload`），否则启动被拒时只躲在 Intent 里的任务会丢。下载任务以 `download_chapter` 表为唯一队列事实源，启动 Intent 只带控制信号、不携带任务列表。
- **`onTimeout` 内只做数秒可完成的收尾**，不得查库/发网络请求/起协程。
- **队列策略收在 `DownloadBatch`**：候选域（书架顺序、跳过暂停书）、暂停标记、孤儿清理与队列计数只写一处；`DownloadRepository` 的队列策略面（取队头/队尾、暂停/继续、孤儿清理、计数）委托它，页面展示用的 `getPausedBooks`/`observeRemainingCount`/`getAllTasks` 仍直读 DAO，不参与策略判定。服务按「取不到可跑任务 + 表内仍有任务」判暂停而非完成（ADR-0036）。
- **批次循环与终态判定收在 `DownloadBatchLoop`**：取篇、跑章、跳过计数、章间隔与「跑空 / 只剩暂停书 / 被用户打断」三分只在那一处；`skippedCount` 是循环侧的事实，Service 收尾时只读它。`DownloadBatchLoopTest` 锁空队列、只剩暂停书、runner 暂停、跳过计数、打断与孤儿清理顺序（[ADR-0049](adr/0049-download-batch-loop-ownership.md)）。
- **单章执行收在 `DownloadRunner`**：缓存命中、强刷删章、空正文判失败、重试耗尽出队与暂停中断不出队都在这里；`DownloadService` 只保留前台生命周期、通知、Intent 分派与按结局收尾。runner 之外逃出的意外异常也停在暂停态、不删任务（不把「没抓成」静默成跳过）。`DownloadRunnerTest` 锁住「失败耗尽出队、暂停不出队」，`DownloadBatchTest` 锁候选域、暂停跳过与孤儿清理。
- **下载中心的选章计划收在 `ChapterSelectionPlan.kt`**：预勾选窗口由 `initialChapterSelection` 给出；未缓存集、确认任务、跳过数与书头三态动作由 `planChapterDownload` 一处算出；`DownloadManageViewModel` 与 `ChapterDownloadSheet` 消费同一份结果，`DownloadBatch` 仍是队列策略的唯一主人。`ChapterSelectionPlanTest` 锁计划本身，`ChapterSelectionTest` 锁三态与区间的纯逻辑（[ADR-0048](adr/0048-single-owner-derivation-extraction.md)）。
- **下载中心的焦点章派生与刷新编排收在 `DownloadCenterSession`**：一级卡片与二级选章同读 `activeChapter(tasks)` 一处算出焦点章，服务结局→该刷哪几面由 `onDownloadState` 返回、`confirmDownload` 的暂停/排队乐观回显由 `optimisticEnqueue` 定义；宿主 ViewModel 只接线，下载中心页（`DownloadManageActivity`）不持有 `when (DownloadState)` 编排（编排只在 ViewModel），「某本书算不算暂停」的真值源仍是 `paused_book` 表（[ADR-0060](adr/0060-download-center-session-single-owner.md)）。

下载中心的当前交互（一级按书任务列表、二级选章、按书暂停/继续）与目录定位解耦见 ADR-0034/0035/0036；实现细节以对应页面代码与 KDoc 为准。

## 8. 阅读器

- **阅读位置只有一个主人：`ReaderSession`**（由 `BookReadViewModel` 持有，并把不可变快照作为 `BookReadState` 暴露在 `uiState`）。会话持有打开时的书架快照、实时 `(chapterIndex, pageIndex)`，并派生章名、章数、滑条值，同时落定 `inShelf`/`shelfChecked`；追更（末章判定、`tag` 归属门、单飞、回读目录整体替换）与换源后的整行收下（`adoptAfterSourceSwitch`）都在会话里完成，书与目录不在页面另存第二份。**阅读会话标记（「上次死在读哪本书」）的写入也在会话内**：三个收书入口经 `ReaderSessionGateway.markReading` 写 `ReaderResumeStore`，页面只在正常退出时清标记，不再各自补记——漏写一处的症状是异常关闭后恢复到上一本书。`ReadBookActivity` 只读 `uiState`、只发 `BookReadIntent`，不再直接访问会话或另挂状态流；正文读取与章节标题等只读动作由 ViewModel 的代转方法提供。`ReaderSessionTest` 锁会话的位置所有权、保存内容（未 adopt 空转）、追更门、换源收下与标记写入，`ReadingProgressFlowTest` 走真 Room 保住端到端口径（[ADR-0048](adr/0048-single-owner-derivation-extraction.md)）。
- **分页与导航是会话之上的适配层**：`ReaderPagination` 仍是视口测量、整章排版缓存与页切片的唯一状态机，`ReaderNavigation` 仍是模式路由与单进度出口，两个 `ReaderTurnController` 仍是它们的适配器；三者都不持有书架快照、也不各自持久化进度——控制器只保留渲染几何（当前页键 / 锚点），交互位置的变化由控制器发起、经同一 `onProgress` 交回会话，会话才是持久化的主人，下文列出的不变量不变。
- **翻页方式有两种且共用分块链**（左右翻页 / 上下滚屏，导航判据 `ReaderTurnMode`、持久化索引 `turnModeIndex`）：两者都由同一条排版分块链给出「第 N 屏的正文」，差别只在容器（三页窗口 + 横向拖拽 / **跨章连续**的竖向列表，章界只有一个标题项、没有「上一章/下一章」链接），故进度口径同为「章内第几屏」、`dur_chapter_page` 语义不变。
- **分页状态机收在 `ReaderPagination`**：视口测量、整章排版缓存、页切片与按行换算都在这一处；`ReadBookActivity` 只把 Compose 测到的视口交进来。**装页组合收在 `ReaderPageLoader`**：取正文、后台分页、哨兵页码解析、切片与失败分档（书源失效经 `reportFailure` 开口、其余静默降级、取消原样上抛）只在那一处，`loadPage` 只委托它。`ReaderPaginationTest` 锁状态与切片边界，`ReaderPageLoaderTest` 锁失败分档。
- **亮度口径收在 `ReaderBrightness`**：SP 键、系统亮度兜底、0..255 → 窗口 0f..1f 换算与「跟随系统即 OVERRIDE_NONE」只在那一处；亮度面板只负责滑条与开关的长相，进入阅读器时由 `restore` 恢复手动亮度（窗口亮度不跨 Activity 生命周期）。`ReaderBrightnessTest` 锁这两条用户可见行为。
- **导航控制面收在 `ReaderNavigation`**：路由判据只有 `ReaderTurnMode`（页面从设置快照读 `turnModeIndex` 作初始模式并驱动重组；切换回调里先 `setMode` 同步判据，再由快照推进触发重组），两个控制器都实现 `ReaderTurnController` 并退化为它的适配器；`gotoPage`（内部委托 `setPosition`）、音量键、换源后的换算都走 `setPosition`/`turnNext`/`turnPrev`，**只驱动当前模式的控制器**；冷启动与重分页另走 `converge`，把另一侧的落点一并预热上（`reportProgress = false`）——另一侧不预热就带着「章号 0」的初值躺着，换模式后新容器成形的那一帧落点是错的，而让它报进度会用另一种模式的屏号盖掉当前进度。两个控制器共用同一份 `onProgress`。`ReaderNavigationTest` 锁模式路由、两档定位与单进度出口。
- **预热侧不补报，当前模式先报可解释的落点**：预热侧（`reportProgress = false`）的探测块加载完成也不得补报；滚屏侧在块数未知时先报目标页码（BEGIN 归一为 0、END 暂报哨兵），块数落定后补报真实块号；翻页侧按页键报目标页码/哨兵，不在加载完成时补报。否则未显示侧会回写旧页，慢加载中退出会把解析不出的 0 落库。`ReaderScrollControllerTest` 锁「预热加载完成不报进度」与「块数未知不报 0」。
- **换模式的旧行数在点击时快照**：效应要等新容器的视口回报才跑，中间可能已经过一次 `rePaginate`（末章追加/字号变化）；现读 `pageLineCount` 会拿到新模式的值，换算退化成同页号。快照位住页面状态，不放进分页状态机。
- **块高一律取排版实测值**（`ReaderTypesetter.measureBlock`），不得用「行数 × 行高」心算；两种模式的正文视口高度不同（滚屏块内不含标题行），故 `pageLineCount` 不同，切换时按**行号**换算落点（`ReaderPagination.convertPageIndex`）。页面上的跳转一律走 `gotoPage`（内部按当前方式路由到对应控制器）——直接调某一个控制器在另一种方式下不报错、只静默失效。
- 滚屏连续列表的三条硬约束：
  - **item 必须带稳定且全局唯一的 key，且 key 只由 `(章, 块)` 构成、不含扁平序号**（LazyColumn 靠 key 在「锚点上方插入 item」时保住画面，而扁平序号会随插入整体平移；重复 key 会锚到另一项、位置静默跳变）。
  - **锚点存 `(章, 块)` 语义值而不是 item 序号**（存序号等于相邻章段一展开就把进度写偏一屏）。
  - **单次上方插入不超过约 100 项**（平台的 key→index 映射只索引锚点附近一个窗口，超窗即锚定失败且不自愈）。
- 阅读进度只在 `onPause` 落库（`ReaderNavigation` 只观察当前模式已显示的屏或滚屏锚定块。`ReaderSession` 在内存保留同一本书最近一次核对成功的位置，翻向未缓存章失败时沿用它。未显示过正文时跳过写入，换书和换源清空快照），且只更新已在架的行（未加书架先读不写库，见 §4.1）；前台 force-stop 与崩溃时 `onPause`/`onDestroy` 都不执行——所以「异常关闭后恢复」的判据只能是**标记残留**，不能靠进度本身。

## 9. 本地书导入

- **导入特性一个家**：扫描器、判重处置、导入器、进程级协调器、Hilt 装配、页面/ViewModel 与预览夹具（`ImportPreviewSamples`）全部住 `module_book` 的 `com.ebook.book.importer`；`lib_book_common` 不再携带导入的编排与页面，只保留导入链路仍要注入的能力：`analyze/local` 的正文读取端口、`BookRepository`/`BookStore` 与判重域类型（`DuplicateBookDetector` / `ParsedBookMeta`）。`module_book` 单测经 `testFixtures(project(":lib_book_common"))` 复用 Fake DAO/书源假件，共享库不再为单一消费者携带导入域代码（ADR-0015 决策 2）。
- **扫描资格与处置可用性各只有一个主人**：`ImportScanner` 收扫描资格（EPUB 一律、TXT 严格 >100KB、按相对根路径整棵跳过 `Android/data|obb`、取消返回已收集前缀、根不存在或不可读返回空），`DispositionPolicy` 收四种处置的可用集（只有命中项含本地书才给 `MERGE`）；`BookImportViewModel` 只提供存储根、挂载判断与取消信号，`ImportBookActivity` 直接读 `Detected.available`，不再自己算 `canMerge`。导入顺序、合并/覆盖语义、判重口径、权限与 UI 文案不变；`ImportScannerTest` 与 `DispositionPolicyTest` 锁这两处判据（[ADR-0048](adr/0048-single-owner-derivation-extraction.md)）。
- **导入判重**：口径是待导入文件的 `comment_key` 等于书架某条目的**当前主键**，不是比 `book_info.name` 书名——键含作者，只比书名会把同名不同作者的两本书判成一本并给出删除入口。
- 处置四个动作（继续添加/智能合并/覆盖/取消——最后一个不导入本文件、批次里的其余文件照常走），非破坏的「继续添加」占主按钮位；顺序一律**先导入新条目、后处置旧条目**，覆盖删旧之前先 `absorbGroupKeys` 吸收旧条目的关联键。
- 补章只对本地目标书，且要求旧书归一化章名序列是新书的**前缀**，分叉即整笔放弃；新索引取现有最大 `durChapterIndex + 1`，不用 `size`（历史删章留下的洞会让二者不等，从而覆写既有章文件）。
- 导入器只负责文件与实体；四表写入统一走 `BookRepository.addToShelf`（内部 `ShelfEntryStore`），不再自己写一份。
- 移出书架与智能合并删除条目时，`Removed` 事件在库事务提交后、章文件清理前发出；清目录失败不阻断「条目已移除」的事实，残留目录由启动对账回收。
- 书籍内容住在 `filesDir/books`；目录名由 `BookStore` 从 `note_url` 派生——本身已是合法单段名就原样用、否则取 md5（网络书的 `note_url` 是 URL，直接当目录名会落成嵌套目录树，启动对账会误删全部网络书章缓存）。本地书派生后逐字不变，`content_ref` 无需迁移。

## 10. 缓存管理

缓存管理页的「缓存」只指 `cacheDir`（图片/临时/其他三档，可清，`cacheBreakdown` 一次遍历分档）；书籍内容住在 `filesDir/books`，由 `BookStore.storageUsage()` 一次遍历给出「占用 + 册数」并单列一行——**不计入可清理总量、本页不删书**（删书唯一入口是书架长按）。该行可点，用 `CLEAR_TOP` 回主页（其 `startDestination` 即书架）；独立运行无该路由时按 `matchRouteMap` 退化为不可点，别留假箭头。把两者合并或在本页顺手加删除，会造出第二个删书入口与两种占用口径。

## 11. 共享 UI

跨模块共享的 Compose 组件（卡片/列表项/标签/封面/头像/空态等）统一归口 `lib_book_common` 的 `com.ebook.common.ui`（`CommonUiTokens` 设计常量 + `CommonCard`/`CommonListItem`/`InfoChip`/`BookCover`/`Avatar`/`EmptyState` 等），字号走 Material typography，兜底默认图与组件同处一档（`drawable-xxhdpi`，不在业务模块留副本），不要在模块内新建重复实现。

- **「三行书条目」这一族**（`BookItemLayout` 常量 + `BookItemFrame` 外壳 + `BookItemMetaRow` 底行）由找书条目与书架条目共用，谁都不该在模块里另起一份同构实现。
- **空态与「取不到内容」的失败态一律走 `EmptyState`**（图标由调用方模块给，共享库依赖不到 iconsExtended）；`lib_common` 的 `NoDataView` 位图插画本仓刻意不用。
- **共享件上浮两步走**：迭代中发现明显的跨模块共性（域无关的工具函数、通用组件等），优先抽到 `lib_book_common` 消除重复；等同类共性积累到能组成完整、通用的功能集时，再整体推荐迁入外部库 `lib_common`（`FileTree.treeSize` 即此类待迁移候选）。

## 12. 启动、路由、版本检查与权限

### 12.1 启动与路由

**TheRouter 的路由表是异步加载的**（`RouteMapKt.asyncInitRouteMap` 走 `TheRouterThreadPool`），启动期用 `matchRouteMap` 探测会把「还没加载完」误判成「没有这条路由」而静默跳过。需要「路由不可用时降级」就用 `createIntent(ctx)` 拿 Intent、判 `component` 非空后自己 `startActivity`，并在启动业务页之前先把主页垫进栈（否则页面起不来时用户停在一片空白）；`navigation()` 不给「是否落地」的反馈，凡是要区分成败的启动期跳转都别用它。

### 12.2 版本更新检查

发布源顺序/failover/`.apk` 过滤等**策略**在 `module_me` 的 `ReleaseRepository`，HTTP 与接缝在 `lib_ebook_api/service/release`，**不得**把仓库层写回 `lib_ebook_api`；该请求走专属 `@Named("release")` 纯净客户端（不带 token、不套解 `RespDTO` 信封的 `CoroutineAdapter`）。两条不变量：**判不出结论就不算检查成功**（远端 tag 解析不出版本、本地版本号读不到 → 按检查失败处置且不写限频时间戳）；**「是否有新版」是派生态**（由上次检查到的 tag 与装机版本现场比较，不落地成布尔量）。**单飞、静默→弹窗升级、关窗取消与结论落盘的编排收在 `ReleaseCheckController`**：环境面（限频判定、成功落盘、角标派生）以 `ReleaseState` 注入，判据在纯 JVM 下由 `ReleaseCheckControllerTest` 锁住，`SettingViewModel` 只转发。

### 12.3 权限

改清单权限前先读 ADR-0022 的逐条判据：删一条的前提是**全仓（含依赖的 lib_common）找不到需要它的 API**，不是「看着没用」；两份 Manifest 的权限条目必须同步增删，改完必须读 `module_app/build/intermediates/merged_manifests/*/AndroidManifest.xml` 核对**合并结果**（库可能把自己声明的权限加回来，必要时才用 `tools:node="remove"` 覆盖）。存储三项（`MANAGE`/`WRITE`/`READ_EXTERNAL_STORAGE`）与 `FOREGROUND_SERVICE*` 不得顺手删；拍照/相册/导入/下载通知四条回归属人工装机验证项。
