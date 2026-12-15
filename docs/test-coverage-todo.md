# 测试覆盖待办

来自原《架构改进计划》未完成项的承接清单（2026-08-05 由 /grill-with-docs 会话迁移）。

- [x] 为 `BookRepository` 添加单元测试（loadBookContent / saveBookContent / updateChapterCache / bookShelfEvents）
  —— 已由 `lib_book_common/src/test/.../repository/BookRepositoryTest.kt` 覆盖（手写 Fake DAO，纯 JVM），
  另含 addToShelf/removeFromShelf 级联、addToShelf 的写事务原子性（整个条目一笔提交、事件在提交后才发）、
  getCachedChapterUrls 短路、getAllBooksWithDetails 孤立清理与章节排序
- [x] 为 `UserSessionManager` 补充 token 同步 TokenHolder 的测试用例
  —— 已完成：`FakeUserSessionManager` 已注入并同步 `TokenHolder`，`UserSessionManagerTest` 已含
  `saveSession should sync token to TokenHolder` / `saveSession with empty token should clear TokenHolder` 等用例。
  **注意该测试测的是假件自洽**，真实现 `AndroidUserSessionManager` 一度零覆盖——会话镜像③
  （`ProfileRepository` 内存昵称/头像流）漏清因此没被发现。本轮已补
  `lib_book_common/src/test/.../domain/AndroidUserSessionManagerTest.kt`（Robolectric + 真 SP/TokenHolder，
  断言 `clearSession()` 一次覆盖三处镜像，并用落盘键白名单锁死「密码不落盘」）
- [ ] 为 mock 数据源添加资产契约测试
  —— 评论侧已完成：`lib_ebook_api/src/test/.../comment/CommentNetworkTestTest.kt` 用文件版
  `TestAssetManager` 直读 `src/main/assets` 跑通生产路径，锁死三条契约：资产形态与解码类型一致
  （`RespDTO<CommentPage>` 包裹）、两份评论资产的 `chapter_url` 交叉对齐（「我的评论」点进评论区不为空）、
  新增评论由 mock 赋 id/作者/时间（防撞列表 key 与本人判定失配）。
  用户侧（`UserNetworkTest`）仍待补——已先用同一口径人工比对过资产形态，修掉 `user_modify_pwd.json`
  残留的旧契约 `data: 1`（与 `RespDTO<Unit>` 错配，mock 下改密码必失败）；补测试时把这类
  「成功以业务码为判据、`data` 一律为 null」的形状一并断言
- [x] 为阅读器翻页窗口状态机（`ReaderPagerController`）添加回归测试
  —— 已由 `module_book/src/test/.../reader/ReaderPagerControllerTest.kt` 覆盖（Robolectric 只提供 Context
  与资源，不渲染 View；`Animatable` 走测试内虚拟帧时钟，控制器必须挂前台 TestScope——
  `advanceUntilIdle()` 不推进 backgroundScope 的任务）。锁死的是「提交翻页时目标页非 Loaded」
  的窗口收敛口径：来路页保留为相邻方向、未知方向收敛为 null，既不让 nextKey 自指造成
  翻页空转（滑完仍停在同一页），也不让失败页成为回不去的死页；并断言翻回去再翻过来会对
  失败页自动重发请求（`ensureLoad` 对已注销 job 的 key 必然重发 = 一次隐式重试）；
  另含一条「已 Loaded 的页不被窗口重算重抓」（`ensureLoad` 的短路，防快速回翻时刚读过的页闪加载态）
- [x] 为正文分页跟进判定（`ChapterPageMatcher`）添加回归测试
  —— 已由 `lib_book_source/src/test/.../analyze/ChapterPageMatcherTest.kt` 覆盖（13 例，纯 JVM）：
  判定基准为目录页原始章节 URL、只对候选链接剥一次后缀（保留扩展名 + 去扩展名兜底）。
  锁死两类回归：「章节号写在连字符后」的站点相邻章不得被判为同章（否则串章），
  以及「第 1 页也带后缀」形态当前宁漏页不串章的取舍（将来上书源分页模板时需同步改该断言）
- [x] 为列表（分类页/搜索页）分页判定添加回归测试
  —— 两处纯逻辑已覆盖：`lib_book_source/src/test/.../analyze/ListPageUrlTest.kt`（8 例，纯 JVM）
  锁死页码换算与首页裁剪——以 `/{{page}}` 结尾的模板首页渲染为裸路径（`/xuanhuan`、`/so/关键词`），
  `?page=` 查询式与页码段在中段的模板不裁；`module_find/src/test/.../mvvm/viewmodel/BookPageMergeTest.kt`
  （5 例，纯 JVM）锁死「按 noteUrl 去重」与「本页无新条目 = 到底」（站点越界页以 HTTP 200 重复返回首页
  书目，只看空页判不到底；重复条目还会撞 `LazyColumn` 的 item key 而抛异常）。
  **已收口（ADR-0057，后由 ADR-0062 迁入 `lib_common` 0.5.0）**：`PageSession` 已随 MVI 迁移退场，分页与刷新状态机改由上游 `PaginationController` + `RefreshController` 收口；`ChoiceBookViewModelTest` 仍以 Robolectric 运行（用例通过真实 `Dispatchers.IO` 轮询），翻页接线用真 `BookSourceRepository` / `BookShelfManager`、只替换 parser 与 resolver/书架仓库假件来锁定。
- [x] 为导入判重与处置添加回归测试（ADR-0023）
  —— 判重口径由 `lib_book_common/src/test/.../domain/DuplicateBookDetectorTest.kt` 锁死（6 例，纯 JVM）：
  同名同作者命中、**同名不同作者不命中**（命中即给删除入口，误判等于删掉另一本书）、作者占位词两边归空、
  比对的是当前主键而非 `book_info.name`（改过匹配名后检测跟随）、secondary 键不参与判重、多命中全部返回并按来源标注。
  处置原语由 `BookRepositoryTest` 锁死：`absorbGroupKeys` 吸收含 secondary 且同名键不重复加行；
  `mergeTailChapters` 前缀对齐只补尾 / 序列分叉整笔放弃且不删新条目 / 索引有洞时接末位之后不覆写 /
  目标是网络书时拒绝。`LocalBookImporterTest` 补 `parseMetadata` 两例（解出书名作者、不写任何表）。
  暂停门的语义由 `module_book/src/test/.../importer/LocalImportCoordinatorTest.kt` 锁死（3 例，纯 JVM）：
  门住在 `LocalImportCoordinator`（不在 `BookImportViewModel`——导入循环与任何页面解耦，进程活着它就活着），
  判重命中即置门暂停整批、处置后两本都保留、`resolveCancel` 跳过且不留任何写入。
  **仍未覆盖**：`getAndSet(null)` 的连点幂等（第二次取到 null 无操作，不会把上一个文件的决策灌给下一个门）
  与处置框交互（UI 侧）——需要 Robolectric，本轮按人工装机验证处理
- [x] 为下载队列的失败重试/出队语义添加测试
  —— 已由 `DownloadRunnerTest` 覆盖：缓存命中、空正文重试耗尽后出队、暂停中断不出队、强刷删旧章
  并失效缓存、取源失败走同一失败通道、成功抓取后出队失败停在暂停态且不重抓；`DownloadBatchTest`
  覆盖候选域、按书暂停跳过、孤儿清理与队列计数。`DownloadService` 只剩前台生命周期、通知、
  Intent 分派与按结局收尾，批次循环与终态判定已收进 `DownloadBatchLoop`（ADR-0049，
  `DownloadBatchLoopTest` 8 例）；其生命周期与通知——含收到 `Paused` 时「`pauseDownload()` 置 false
  并改写通知 + `isPause()`」两步——仍按人工装机验证（见本文件末『架构深化』清单第 3 条）。
- [x] 下载批次循环、装页组合、亮度口径、设置快照、版本检查编排与书架标记收窄宿主（架构深化，2026-10-24）
  —— `DownloadBatchLoopTest`（8 例）锁空队列/只剩暂停书/runner 暂停/跳过计数/打断与孤儿清理顺序；
  `ReaderPageLoaderTest`（7 例）锁装页组合与失败分档（书源失效开口、其余静默、取消上抛）；
  `ReaderBrightnessTest`（5 例，Robolectric）锁 SP 口径与窗口亮度恢复；`ReadBookControlTest`（7 例）
  锁设置快照每次写入推进、越界不推；`ReleaseCheckControllerTest`（8 例）锁单飞、静默→弹窗升级、
  关窗取消与「判不出不落盘」；`SearchBookMarkTest`（6 例）与 `BookShelfManagerTest` 新增 5 例锁
  书架快照与「已加书架」标记的单点应用；原生取文由 `JsoupBookParserTest`（5 例）在纯 JVM 锁住。
  设备项：阅读器字号/纸张/点击与按键翻页/翻页方式即时生效，下载批次在暂停→继续后仍从队头续跑。
- [x] 为下载中心的选章计划（`ChapterSelectionPlan`）添加回归测试（架构深化，2026-10-23）
  —— `module_book/src/test/.../download/ChapterSelectionPlanTest.kt`（10 例，纯 JVM）锁住计划轮廓：
  预勾选取焦点章起 50 章并剔除已缓存/排队、无有效焦点章为空集、窗口封顶末章；未缓存集合同样排除排队；
  确认计划按序构造任务且 `forceRefresh = true`、书名/封面取自 `BookChapterSelection`（章节行无此字段）；
  越界勾选被丢弃、有效数取实际任务数、跳过数只数已在队列者；三态动作矩阵（有队列→暂停、有队列已暂停→继续、
  无队列→下载）；空勾选已暂停有队列时继续且不下发、空勾选无队列时下载不可用。
  `ChapterSelectionTest`（23 例）与 `ChapterDownloadStatusTest`（6 例）保持原样、口径未变。
- [x] module_login 从「测试全是渲染冒烟」补到逻辑级（C7，2026-11-02，ADR-0061）
  —— 该模块原先 8 个测试是 7 个 `LoginScreensRenderTest` 渲染冒烟 + 1 个示例，发码倒计时的 60 秒口径只靠
  页面断言间接覆盖。倒计时抽成 `CodeResendCountdown` 后，时间口径由 `CodeResendCountdownTest`（5 例，纯 JVM，
  虚拟时间）锁住：启动即 60、每秒递减、60 秒归零、重启不叠加、宿主 scope 取消后不再写状态；注册/验证/改密
  四屏的渲染仍由 `LoginScreensRenderTest` 覆盖。**已补（ADR-0062）**：`LoginViewModelTest`、`RegisterViewModelTest`、
  `ModifyPwdViewModelTest` 以假账号窄面 + `uiEffect` 收集锁住登录/注册/改密的副作用顺序与各请求入口的 A0230 静默；
  发码请求编排本身仍只能人工装机验证。
- [x] 为下载中心的焦点章派生与刷新编排（`DownloadCenterSession`）添加回归测试（架构深化 C8，2026-11-01，ADR-0060）
  —— `module_book/src/test/.../download/DownloadCenterSessionTest.kt`（4 例，纯 JVM，无 Android 依赖）锁住会话单主：
  一级卡片与二级选章**同读** `activeChapter(tasks)` 得到同一个焦点章（旧写法两处各算、靠「与一级卡片同口径」
  注释维持的病根就此消失）；书在架但零任务（活跃章 URL 不属这本书）不给焦点；`onDownloadState` 对
  Progress/Paused/Finished 都返回「两面都刷」的路由，且暂停/完成时 `isDownloading` 收起、焦点章随之为 null
  （防队列里的章冒充「正在下载」）；`optimisticEnqueue` 确认后即时收起 `paused`、把新勾章并入 `queuedIndices`。
  ViewModel 接线（删 `activeChapterUrl`/`isDownloading` 裸字段、`LaunchedEffect` 的 `when` 编排移出 Composable）
  属页面级联，`BookScreensRenderTest` 的下载一级渲染冒烟保持绿；服务侧「先入库再拉服务、暂停不出队」等语义
  仍由 `DownloadBatchTest`/`DownloadRunnerTest`/`DownloadBatchLoopTest` 锁住，本会话不回查库、不碰队列策略
- [x] ~~为 `CommentRepository` 添加单元测试（当前**零覆盖**）~~
  **已覆盖（2026-09-07 评论分页改造时）**：`CommentRepositoryTest`（纯 JVM，`CoroutineAdapter` 的
  刷新器/事件总线/令牌桶直接构造，假件路子沿用 `SessionTokenRefresherTest`，未引入 Robolectric）
  锁住：空键守卫（**不发请求**直接返回空页——防的是契约（M2 spec §3.2.1）里
  「`comment_keys` 缺失 → 返回全局最新列表」的分支）、整页/短页/空页的 hasMore 推导
  （不依赖服务端 total）、page/pageSize 透传、非成功业务码与数据源异常的失败翻译、
  data=null 兜底。页合并（去重 + 全局时间倒序）由 module_book 的 `MergeCommentPageTest` 锁住；
  mock 聚合查询的切页契约（页间不重叠、并集覆盖全集）补进 `CommentNetworkTestTest`。
  **已收口（ADR-0057，后由 ADR-0062 迁入 `lib_common` 0.5.0）**：`PageSession` 已随 MVI 迁移退场，翻页控制改为上游 `PaginationController(initialPage = 1)` + `RefreshController`，`BookCommentsViewModelTest` 现已脱离 Robolectric 改为纯 JVM 测试。
- [ ] 为 Compose 页面添加 UI 测试
  —— 首个样例已落地：`module_book/src/test/.../shelf/DownloadQueueActionRenderTest.kt`，
  锁住书架顶栏下载角标在 1/2/3/4 位剩余数下都被完整画出（回归的是 material3 1.4.0 起
  `IconButton` 容器自带 `.clip(shape)`、把悬浮在锚点之外的角标切成齐边口）。
  可复用的回路是 Robolectric `@GraphicsMode(NATIVE)` + `createAndroidComposeRule<ComponentActivity>`
  + `decorView.draw(Canvas(bitmap))` 数探针色像素；**`captureToImage` 在此不可用**
  （走 PixelCopy + frame commit 回调，paused looper 不驱动，2s 必抛 `ComposeTimeoutException`）。
  **仍未覆盖**：其余 Compose 页面（列表滚动、对话框、手势）同样只能用像素断言锁「画出来没有」，
  按此回路逐页补
- [ ] `AuthInterceptor` 测试归属 lib_common（android-foundation 仓库，随认证体系对齐后不再在本仓库维护）
- [x] 阅读器位置收进单一会话（`ReaderSession`）后的回归
  —— `module_book/src/test/.../reader/ReaderSessionTest.kt`（37 例，纯 JVM，假网关）锁位置所有权：
  书架快照与实时章页分离、`saveProgress` 把实时位置合并进副本（未 adopt 为 no-op）、标题/章数/滑条派生与封顶、
  在架查询命中/未命中；加架（含挂起期间换书不标记新书、追更换目录实例不误判换书）；追更收口：末章判定、`tag` 归属门、单飞、回读目录整体替换、
  回读期间换书即作废；换源 `adoptAfterSourceSwitch` 整行收下并把位置复位到新条目；三个收书入口写阅读会话标记
  （`openFromStore` 取不到行时不写、`saveProgress` 不碰它）。
  `ReadingProgressFlowTest`（7 例，Robolectric）以真 ViewModel + 真仓库 + Room 内存库跑真 SQL 的端到端；既有用例经会话读写，新增用例锁「页面只读 `uiState`、只发 `BookReadIntent`」的 MVI 接线。
- [x] 聚合搜索的轮次协议收进单一会话（`AggregationSession`）后的回归
  —— `module_find/src/test/.../search/AggregationSessionTest.kt`（16 例，纯 JVM）锁协议：
  `startSearch` 整块重置（游标、结束集、已见条目）、`beginRound` 从上一轮观测算请求（活跃源最小游标 +
  跳过已结束源）、游标按源保存，覆盖页号推进、已结束源跳过与换词重置、软 404 零新增即判该源结束、
  部分源失败不算 `allFailed`（展示由 `SearchViewModelTest` 的接线用例锁住）、全部源失败才进错误态、
  `AllFinished` 为消失源补齐进度、所有源都到底时收尾判没有更多、非空轮遇致命异常仍补齐进度、
  空源集合既不算失败也没有更多、进度随 Started/Finished 变化。
  `SearchViewModelTest` 仍是接线测试（结果合并/list、历史、书架标记与覆盖层渲染）。
- [x] 书源接口按调用方拆成四个窄面（架构深化，2026-10-23）
  —— `BookSourceManager` 收敛为 `SourceResolver` / `SourceCatalog` / `SourceAdmin` / `SourceCodec` 的聚合类型，
  10 个生产注入点改注入最窄面；8 个完整测试替身（两份具名 `FakeBookSourceManager` + 六份内联类替身）
  只实现测试实际调用的面，另有 `SourceBindingTest` 的匿名委托与 `ReadingProgressFlowTest` 的 Proxy
  两份替身，合计 10 份。`BookSourceManagerImplTest` 仍以聚合类型测实现本身：直接调用已删的
  `getEnabledSources` / `getSourceByUrl` 的 4 个用例改用 `getAllSources()` / `observeSources()` 断言，
  锁住的语义（实体列覆盖、禁用不切断归属、脚本行不进规则面）不变；各消费者既有单测断言零改动、全绿。
  Hilt 四个窄面各 `@Binds @Singleton` 指向同一个 `BookSourceManagerImpl`（聚合绑定已删），
  绑定完整性由编译期 Hilt 图校验兜住。
- [x] 导入扫描与处置可用性收进纯策略模块（架构深化，2026-10-23）
  —— `module_book/src/test/.../importer/ImportScannerTest.kt`（9 例，纯 JVM，临时目录）锁扫描资格：
  100KB 边界两侧（`small.txt` 恰 100KB 不入选、`big.txt` 多 1 字节入选）、EPUB 一律、其它扩展名不入选、
  嵌套目录入选、`Android/data` 与 `Android/obb` 整棵跳过、入口即取消返回空、中途取消返回已收集前缀、
  大写扩展名入选、空目录与不存在/不可读根返回空（`isFile` 门由实现审阅对齐，纯 JVM 临时目录造不出
  非目录特殊条目）。`module_book/src/test/.../importer/DispositionPolicyTest.kt`（4 例）锁处置可用集：
  无命中与仅网络书命中都不给 `MERGE`，本地书命中与混合命中给 `MERGE` 且 `canMerge` 同一判据。
  `LocalImportCoordinatorTest` 断言未改、原样通过；处置框交互（四个动作各点一遍）仍只能人工装机验证
  （见下方《人工装机验证清单（本地书导入与评论分页改造）》第 5 项）。

## 本轮（2026-09-03 评审）明确延后的技术债

- [ ] **`module_find` 全量跑偶发 `UncaughtExceptionsBeforeTest`（真实 IO 协程漏过 `resetMain`）**
  —— 症状：`./gradlew test` 整跑时 `SearchViewModelTest` 里某一条失败，异常本身却写着「there were
  uncaught exceptions **before the test started**」，真正的泄漏者是同一 worker 里先跑的某个类；
  stderr 里的现场是 `DispatchedCoroutine{Completed}@…, Dispatchers.IO` 恢复父续体时报
  `Dispatchers.Main was accessed when … the test dispatcher was unset`。
  根因形状：ViewModel 的 `init`/写库路径上有 `withContext(Dispatchers.IO)`，跑在**真实** IO 线程、
  不受虚拟时钟控制，用例结束时可能仍在飞，而 `@After` 的 `Dispatchers.resetMain()` 不等它落地。
  归因难在它是**跨类污染**：单跑该类三次、整模块连跑五次、再加一次全项目 `test --rerun-tasks`
  （331 个 task 全部重新执行）都不复现，只有负载/顺序凑对了才出现。
  两条候选修法（择一，别用 sleep 兜）：① 给测试作用域注入可替换的 IO 派发器（本仓已有先例：
  `BookSourceManagerImpl` 的 `scope` 构造参数就是「唯一为可测性做的让步」），让那趟活落在虚拟时钟上；
  ② `@After` 里先取消 `viewModelScope` 再**有界**排空调度器，并把「不该有在飞协程」写成显式断言。
  本轮不动它：与脚本书源/沙箱执行器无关，且改的是他人模块的测试基建。
- [ ] **`xrn1997.android.compose` 约定插件自带 `isModule` 分支并重复应用基础插件（当前休眠：根 `includeBuild` 为注释态）**
  —— 2026-09-04 两仓对齐后 `xrn1997.android.compose` 已是与 android-foundation 一致的**唯一 ID（无别名）**，
  但「同 ID」不等于「同实现」：android-foundation 版不自套基础插件、且额外注入 compose ui-test 依赖，
  本仓版按 `findProperty("isModule")` 自行应用 application/library（差异与影响见 ADR-0020）。
  本仓实现里该分支原为 `module_main` 只挂组件插件时的便利，如今 `module_main` 已同时应用
  `xrn1997.android.component`（它本就按 isModule 应用基础插件），compose 插件里的自套是冗余的。
  一旦取消根 settings 的 `includeBuild("lib-common-build")` 注释恢复本地联动，命令行 `-P` 就会渗进去：
  `lib_common` 已自行应用 `xrn1997.android.library`，又被 compose 插件套上 `com.android.application`——
  `'com.android.application' and 'com.android.library' plugins cannot be applied in the same project`。
  根治方向（对齐 android-foundation 形态）：compose 插件不再自套基础插件、只加 compose 能力
  （模块先应用 library/application），删掉 `isModule` 分支后该坑从根上消失。
  当前规避方式见 `gradle.properties` 注释（独立调试直接改文件，勿用 `-P`）
- [x] **零调用方的 Room DAO 方法已删**（零碎清理，2026-11-01，提交 `refactor(all): 清理零调用方接口与 DAO 方法`）
  —— 按 ADR-0015「无任何调用方 → 删除」删掉 `BookShelfDao.getAllBooksFlow`、`getBooksByUrls`、
  `getCount` 与 `DownloadChapterDao.getFirst`（两套测试替身的对应 override 同批移除；全仓 grep 无调用方，
  也无反射/字符串调用路径——Room DAO 只经接口与注解处理器生成代码触达）。
  原条目还把 `BookShelfDao.getBookFullInfoByUrl` 列为零调用，复核发现它有真实调用方
  （`BookRepository.getBookWithDetails`、`module_book` 的 `DownloadRepository`），**不删**——原结论有误，已修正。
  同批清理：`BookSourceDataSource.getCurrentRule()` 声明与实现零调用删除；
  `JsoupBookParser.rule` 收成 internal（依赖方那两条「缓存换新行」断言判冗余删除，实例更换由 `assertNotSame` 锁住）。
- [ ] **独立调试宿主绕过 `clearSession()`**：`module_login/src/main/test/debug/MainActivity.kt:73`
  的「退出登录」只 `SPUtil.remove(SP_IS_LOGIN)`，不清 `user_session` SP 与 `ProfileRepository` 内存态——
  与本轮修掉的「会话三处镜像未一并失效」是同一类缺陷（仅影响独立调试宿主，不影响集成构建）。
  修法：改调 `userSessionManager.clearSession()`；同批已把 `module_book` 调试宿主的模拟登录改成走
  `saveSession`（见其类 KDoc）
- [ ] **一次性操作的在途闸门没有被测试锁住**（C1 引入）
  —— `SettingViewModel.runLogout` 的「连点只放行一次」由 `SettingViewModelTest` 在 JVM 下断言
  （provider 是可注入的假件）。`CacheManageViewModel.clearInProgress` 与
  `ModifyViewModel.submitInProgress` 是同一条纪律，仍无对应测试。**构造 VM 已经不是障碍**
  （`CacheModel` 改收 `File` 根后，`CacheManageViewModelTest` 三例已在纯 JVM 下锁住
  「书籍内容单列呈现、不进可清理总量、`clearAll()` 不动书籍文件」）；缺的是**计数点**：
  `CacheModel` 是 concrete 类且清理跑在真实 `Dispatchers.IO` 上，既没法让第二次调用确实落在
  第一次在途期间，也没有「执行了几次」可断言——硬凑时序只会得到一只随机器负载闪的 flaky 测试。
  解锁方向：给清理路径留一个可注入的挂起钩子（或把「一笔清理」收进带状态的小接缝）。
  `ModifyViewModel` 侧同理（`ModifyRepository` 只注账号资料面 `AccountProfile`，假件是两个方法而不是原先十方法的 `UserDataSource`，ADR-0059 后构造成本已降）。
  本轮按人工装机验证处理（见清单第 8 项）
- [x] ~~**第二份字节格式化实现（`module_book` 的 `convertByte`）暂不收口**~~
  **已收口（2026-09-07）**：`formatSize` 上移至 `lib_book_common/util/FormatSize.kt`，
  `module_book` 的 `convertByte` 删除、改调共享 `formatSize`；
  `module_me` 的本地 `formatSize` 删除、三处 import 改指共享件。
  展示口径统一为 `formatSize`（`Locale.US` + 空格分隔）。
  最终家仍是 `lib_common`，本轮先落 `lib_book_common`，等下次联动窗口上移
- [x] ~~**「我的评论」页每次配置变更都重拉全量评论**~~（2026-09-06 从依赖源码证实）
  **已修（2026-11-01）**：`CommentViewModel` 加幂等入口 `loadData()`（`list` 为空才 `refreshData()`），
  `MyCommentActivity.initData()` 改调它——首开才拉、有数据时转屏不重拉、失败后列表仍空时
  错误页重试钩子 `onNetworkErrorRetry()` 照常生效
  （提交 `fix(module_me): 我的评论页转屏不再重拉全量`）。`initData()` 仍身兼首次加载与
  错误页重试钩子双职责，是后续 C7 约定要统一的对象，本次只加守卫、不动职责划分。
  **脚手架缺口保持登记**：`CommentViewModel` 要真 `CommentRepository`，后者的 mock 数据源
  `CommentNetworkTest` 需要 `Json` + `TestAssetManager` 两件套（本仓 `lib_ebook_api` 的
  `CommentNetworkTestTest` 用的是文件版 `TestAssetManager`），搭这套脚手架的成本远超这条
  一行守卫本身，故与既有的「VM 接线需 Robolectric + 假仓库」缺口一并处理

## 人工装机验证清单（本地书导入与评论分页改造，2026-09-06）

自动测试已锁死的不重复列：判重口径与处置原语（`DuplicateBookDetectorTest` / `BookRepositoryTest`
含 `updateMatchMeta` 修键与事务性）、TXT/EPUB 解析与封面、编码探测与规范化、章文件与两层缓存、
md5 短路、mock 评论契约含迁移计数（`CommentNetworkTestTest`）——本轮共 205 例全绿。
以下只列自动化够不到的**设备项**，按风险排序。

### 1. Room v2→v4 覆盖安装（迁移链 `MIGRATION_2_3` → `MIGRATION_3_4`）

前置：装的是改动前版本（v2，仍含 `book_content` 表），书架上同时有 ①至少一本本地导入的
TXT ②至少一本网络书源加进书架的书。

1. 记下网络书的阅读进度与"已缓存 y/z"数字。
2. 覆盖安装改动后的包（不要清数据），迁移自动连跑 v2→v3→v4。
3. 打开书架：本地书应全部消失——设计如此（spec §2 决定 9：可再生数据不背兼容），不是 bug。
   网络书仍在、**阅读进度不变**。
4. 网络书"已缓存"数字预期**归零**：`MIGRATION_3_4` 只删 `book_content` 表与 `has_cache` 列，
   **不把旧正文搬成章文件**（正文属可再生数据，迁移不搬运，与上一步本地书消失同一取舍）。
   重新发起下载即可恢复，之后 `files/books/<noteUrl>/` 下应重新出现 `cNNNNN.txt`。
5. `adb logcat -b crash` 应无 FATAL EXCEPTION。
6. 重新导入那本 TXT（顺带走 §3 的判重链路）：数秒内出现在书架、点开能翻页；
   `adb shell run-as <包名> ls files/books` 应看到以 32 位 md5 命名的目录。

### 2. 外部打开（本轮修复项，`BookImportRepository` 零自动化覆盖）

1. 文件管理器对 `.txt` 用「打开方式」选本应用 → 应导入并直接进阅读器，书名来自**真实文件名**
   （不是 `import-<数字>`），作者按文件名解析或显示占位词。
2. 同样路径打开 `.epub` → 同上。两份清单（`src/main/` 与 `src/main/module/`）都挂了
   `application/epub+zip` 过滤器，content/file 两种 scheme 最好都过一遍。
3. 外部打开同一文件两次 → 第二次不产生重复条目（md5 短路逻辑已由单元测试锁死，
   这里验的是 Uri→暂存链路保真名）。
4. 导入结束后 `adb shell run-as <包名> ls cache` 不应残留 `import-<数字>` 目录
   （暂存目录随成功失败都会清）。

### 3. 强制刷新与两层缓存失效（本轮修复项）

1. 打开一本**网络书**某章 → 菜单「强制刷新缓存」→ 重抓完成后正文为新内容，且**翻页页序不错乱**
   ——旧行偏移配上新正文的症状是"页数没变但内容接不上"，正是本轮修的缺陷。
2. 强刷失败（可断网模拟）→ 提示跳过章数、常驻通知消失，不崩溃也不空转。
3. 阅读中换字体字号 → 立即按新字号重排（`ChapterLayoutKey` 已把字号编进键，
   自动化锁的是缓存行为本身，这里验阅读器接线）。

### 4. 评论链路（M2；空键守卫已由 `CommentRepositoryTest` 锁死）

1. 章评论区**空聚合键**入口应显示空态、不发请求。注意：mock 资产的评论全带 `comment_key`，
   此路径在 mock 下不可达，需连真实后端用 `comment_key` 为 null 的旧数据验
   （契约 §3.3 允许旧数据为 null）。
2. mock 构建（`assembleMockDebug`）下走一遍发表/删除/长按删本人评论。
3. 详情页进「编辑作品信息」（新页面 `EditBookMetaActivity`）：改主匹配名 → toast 的迁移条数
   应等于本人该键的全部行数；返回章评论区，旧键评论仍在（读并集）。
   键重算与切主键逻辑已由 `updateMatchMeta` 两条测试锁死，这里只验 UI 接线与文案。
4. **书评页分页（2026-09-07 分页改造）**：滚动到底应自动追加下一页，列表无重复条目、时间倒序
   不错乱；翻到尽头后触底不再发请求；加载失败（可断网模拟）后停止自动重试，下拉刷新一次即恢复
   自动加载。**mock 构建下即可完整走通**：页大小 20（`CommentRepository.PAGE_SIZE`），
   热章 `ck1:tianqi#0` 种子 45 条（第一章进阅读器 → 打开章评论区 = 3 页），mock 资产
   `chapter_comments.json` 专门为这一演示扩容，无需真实后端。

### 5. 导入判重与处置框

判重口径、处置原语、暂停门语义已分别由 `DuplicateBookDetectorTest`、`BookRepositoryTest`、
`LocalImportCoordinatorTest` 锁死（见上方待办条目）。
**此处原先写作「6 条见 ADR-0023『验证』节」，是不成立的引用**：该 ADR 只有背景/决策/权衡/落地状态四节，
从未有「验证」节——本仓 ADR 一律不挂人工装机验证项。真正够不到的设备面是**处置框本身**：
四个动作各点一遍（继续添加/智能合并/覆盖/跳过）后书架条目数与阅读进度的实际呈现，
以及它跑在真实 Uri/文件链路上的形态（与第 2 项同一条路径）。

### 6. 性能基线回填（spec §6 仍空着）

`./gradlew :module_book:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.ebook.book.ImportBaselineTest`
（夹具由测试自建：2000 章 / 约 6MB），从输出 `BASELINE elapsed=… chapters=… fileKb=… memDeltaKb=…`
行回填 spec §6；**改前**侧须切 develop_book 分支跑（夹具随旧链路留在该分支，提交 2f248fa）。
EPUB 手工夹具：`node scripts/generate_test_epub.js` 在仓库根生成 `test_book.epub`（已 gitignore），
push 到设备后供第 2 项的 EPUB 入口使用。

### 7. 既有待办（引用，不重复展开）

- 下载服务失败重试/出队语义（本文件上方待办条目）
- 导入页暂停门与处置框交互（本文件上方待办条目）
- 权限四条回归：拍照/相册/导入/下载通知（ADR-0022）

### 8. module_me 登出收尾、一次性操作闸门与缓存页书籍行（C1、C6，2026-09-06 架构评审轮）

登出的顺序、失败容错、闸门与加载态已由 `SettingViewModelTest` 锁死；迁入 MVI 后 `SettingEffect`（`ShowToast` / `Finish`）可经 `uiEffect` 直接收集断言（本组用例仍只锁顺序/闸门/覆盖层，未引入 Turbine）。仍需真机验证的是宿主消费 `SettingEffect` 的 UI 表现与旋转本身。

1. 登录后「我的 → 设置」点「退出登录」并确认：期望等待态转起 → Toast「退出登录成功」→ 页面关闭 →
   「我的」页回到未登录态，昵称与头像一并清掉（不留上一身份）。
2. **点完确认后立刻旋转屏幕**：转回来期望登出仍然完成。修复前这里会停在登录态且毫无提示——
   登出原先挂在页面作用域上，转屏取消协程就把 `clearSession()` 一起吞了。
3. 各连点两次：「退出登录」确认、「清理全部缓存」、缓存 Sheet 内「清理图片缓存」、「保存昵称」——
   期望每样只有一条提示、一次结果；清理期间应有等待态而不是「按了没反应」。
4. 后端侧确认该用户 refresh token 已全部作废（拿旧 token 调 `POST /api/auth/refresh` 应被拒）。
5. 独立模式（`gradle.properties` 的 `isModule` 临时改 `true`，勿用 `-P` 覆盖，验完改回）重复第 1 项：
   期望只有本地清理生效、不闪退。
6. 头像裁剪页连点两次「确定」：期望只回传一张图，缓存管理页的临时文件里不堆第二份 `cropped_*.jpg`。
7. 「设置 → 清除缓存」页看**书籍内容**行（值形如「6.8 KB · 2 本」）：期望数字与书架藏书量级相符
   （一本 2000 章约 6 MB）、册数与书架一致，且明显大于「缓存总占用」；点「清理全部缓存」后期望
   该行数值不变、回书架书都还在、点开还能读；集成态该行应带右箭头，点一下期望直接落回书架
   （设置与缓存两页一并出栈，返回不再回到设置页）；独立模式（`isModule=true`）重看一次，期望无箭头、不可点。
   另：导入中途杀掉进程再进本页，期望那本**不计入册数**（`.tmp` 暂存是半成品，等对账回收）。

## 人工装机验证清单（书库缓存重构，2026-09-08）

缓存策略（TTL/SWR/强刷/回写守卫/按源分区/取消原样上抛）与文件形态（含**残留 `.tmp` 被下次写入
消费掉**）已由 `LibraryDiskCacheTest`（8 例）、`BookSourceRepositoryLibraryCacheTest`（10 例）、
`LibraryViewModelTest`（10 例，含真文件缓存路径）锁死，共 28 例全绿。以下只列自动化够不到的**设备项**。

### 1. 下拉刷新为真刷新（本轮修复的主缺陷）

1. 进书城等书目出来 → 下拉刷新：期望转圈数秒（真在逐分类抓页）后收口，可对着站点实际内容
   变化确认拉到的是新数据；同源刷新期间列表**不闪空**。
2. 断网下拉刷新：期望转圈收口、列表保留旧书目（不清空、不误报「书源已失效」）。

### 2. SWR 双发射与 TTL

1. 首次进书城（无缓存）走网络出书目；杀进程重进：TTL（6 小时）内**秒显**且 logcat 无解析请求。
2. 调设备时间 +7 小时重进书城：期望先秒显旧书目、数秒后自动换成新书目（双发射肉眼可辨）。

### 3. 缓存管理页与迁移

1. 进过书城后打开「设置 → 清除缓存」：期望「其他」档出现 `library_cache` 条目并计入占用。
2. 单独清理「其他」（或「清理全部」）后重进书城：期望触发重拉；「书籍内容」行不受影响。
3. 从旧版本覆盖安装（设备上已有 `ACache` SP 文件）：进书城正常拉取；可选
   `adb shell run-as <包名> ls shared_prefs` 核验 `ACache.xml` 已被清掉。

### 4. 换源与坏源

1. 两个源互切：已缓存侧秒显（不发请求），未缓存侧走网络。
2. 书源管理页删除当前源后回书城：期望显示「当前书源已失效」引导（换源/重导），无列表闪烁。

## 人工装机验证清单（脚本书源阶段一，2026-09-08）

出身判别、三项警示与出身标记、双后端路由与 `addScriptSource` 的列覆盖策略已由 `BookSourceValidatorTest`
（17 例）、`BookSourceViewModelTest`（22 例）、`BookSourceManagerImplTest`（63 例）、`SourceStorageJsonTest`
（4 例）锁死；`AppDatabaseSchemaTest` 把 schema 的**结构**锁在「差集恰好是那一列、迁移 SQL 与建表语句
同字」这一层。手写迁移的**行为**如今也有覆盖：`BookSourceMigration6To7Test` 用裸 `SQLiteConnection` 直接
驱动 `DatabaseModule.MIGRATION_6_7.migrate(...)`，跑在**生产同款**引擎上——`BundledSQLiteDriver` 的 JVM
变体（`androidx.sqlite:sqlite-bundled-jvm`）已作为 `lib_ebook_db` 的 `testImplementation` 依赖引入，实测
引擎为 SQLite 3.50.1，故 `ALTER TABLE … DROP COLUMN …` 真能跑（该迁移为此声明为 `internal` 而非 `private`）；
用例断言「内置行被清、用户导入行保留、列已消失」，并以 `SELECT sqlite_version()` 守卫引擎 ≥ 3.35。
**其余历史迁移（`MIGRATION_1_2` … `MIGRATION_5_6`）仍是 private、未被行为驱动**，只有 schema 结构侧断言
与人工装机验证兜着。以下只列自动化够不到的**设备项**。

### 1. 覆盖安装 v5→v6→v7 迁移（链上的 `ALTER`/`DELETE` 仍要在真库上跑完）

前置：装的是改动前的版本（v5），书架有藏书、书源页有若干源（当时含随包下发的内置源）。

1. 覆盖安装本分支的包（**不要清数据**）。
2. 打开书架与「设置 → 书源管理」：藏书与用户导入的书源都应在；**随包下发的内置源已被 v6→v7 清掉**，
   当时绑着它的书按既有语义显示「书源已失效」——这是预期结果，不是回归。
3. 存量行的 `format` 应全为小写 `native`：`adb shell run-as <包名> exec sqlite3 databases/ebook.db "select url, format from book_source"` 逐行看。
   设备上没有 sqlite3 时退一步——每个存量源都照常解析得出内容，就说明没有一行被路由到脚本桩
   （**当时的判据**：脚本行求值必抛「解释器尚未实现」；解释器落地后桩异常已删除，这条退路随之失效，见第 7 项的作废说明）。
4. `adb logcat -b crash` 无 FATAL EXCEPTION（本项目未开破坏性迁移，迁移失败只会崩、不会静默清库）。

### 2. 导入含 `<js>` 的脚本书源

1. 用「设置 → 书源管理 → 导入」选一条规则里带 `<js>…</js>`（或字段以 `@js:` 取值）的社区 JSON。
2. 预览行应带「脚本」出身标记 + 「含可执行脚本代码」警示行，且状态仍是**通过**（`校验通过`）、
   计入「确认导入 N 条」。
3. 确认后重进书源页：该源在清单里、启用开关可拨、可删除。

### 3. 导入纯声明式脚本书源（原文里没有脚本）

1. 一条只有声明式字段的脚本格式源：预览只有「脚本」标，**一句警示都没有**。
2. 入库后该行**不出现「导出该书源」**（脚本行的 `rule` 只是按实体列合成的展示空壳，导出会产出一份
   看着成功实则空规则的文件）；「导出全部」的产物里也不含它。

### 4. 混合包里一条脚本 JSON 字段类型错

1. 整包混排三条：一条好的原生规则 + 一条好的脚本书源 + 一条 `bookSourceType` 装了非数值的脚本源。
2. 期望只坏第三条：报「脚本书源 JSON 无法解析…这一条不会被导入（其余条目不受影响）」且**不给警示**
   （解不出就不拿模型默认值猜字段），另两条照常通过并入库。
3. 收尾统计应为「导入成功 2 条 / 覆盖 0 条 / 失败 1 条（校验未通过）」，而不是整包回滚。

### 5. 同 URL 跨出身重导的文案

1. 先导入一条原生规则源（url = X），再导入一条同 X 的脚本书源：预览标记应是**「将覆盖原生规则书源」**，
   不是光秃秃的「将覆盖」。
2. 反向再来一次（用 X 的原生规则覆盖那条脚本行）：标记应是**「将覆盖脚本书源」**，
   且覆盖后该行恢复「导出该书源」、能正常解析（一主键一行，不残留脚本形态）。

### 6. 原生源全链路回归（解析器一族换了模块，行为必须零变化）

1. 书城首屏出书目 → 下拉刷新是真刷新（转圈数秒、不换页不闪空）。
2. 搜索 → 详情 → 目录 → 正文，其中正文挑一本**分章跨页**的书（验分页跟进）。
3. 阅读器内换源、离线下载整本、下载完断网读正文。
4. 任一环节内容错乱都是回归：本轮迁移只搬代码位置（`lib_book_common` → `lib_book_source`），没动语义。

### 7. 脚本书源求值给出的是「解释器未实现」（已由 2d 作废）

> **2026-09-09 作废**：解释器（Plan 2 之 2a~2d）已落地，桩解析器与桩异常删除，脚本行不再报
> 「引擎未实现」——它现在会真去求值。本项判据被文末「人工装机验证清单（脚本书源阶段二）」的第 1、3
> 项取代（那里的口径换成：失败要报**真**根因，而不是任何「还没实现」的兜底话术）。留文不删，是为了
> 让读者知道这条曾经是唯一可行的处置提示。

1. 书架挑一本网络书，导入一条与该书归属源同 URL 的脚本书源覆盖掉原源（即第 5 项那一步），再打开它。
2. 期望提示是「脚本书源解释器尚未实现…待引擎升级后自动生效」这一类明确说法（正文、目录、搜索任一路径同理）。
3. **不是**静默的空列表/永久加载态，**也不是**「当前书源已失效」——后者会把用户支去重导一条本来好的源
   （重导一百次引擎还是没有）。

## 人工装机验证清单（脚本书源阶段二，2026-09-09）

解释器四段（2a 词法 / 2b HTML 求值 / 2c JSONPath 与取文 / 2d 装配与接线）已全线落地：`ScriptBookParser`
实现 `BookParser` 五面与 `BookContentParser`（原名 `ScriptContentParser`，ADR-0050）正文接缝，桩解析器与桩异常删除，聚合搜索候选含脚本行。
上述行为由 `:lib_book_source`（330 例，含 `ScriptSourceEndToEndTest` 的三型合成源全链）与
`lib_book_common` 的 `JsoupSourceReaderTest`（脚本分支 3 例）、`BookSourceManagerImplTest`（工厂换真
解析器 + 脚本行为候选）锁住。**真实源语义的金标准已就位**：`ScriptRealSourceGoldenTest` +
`src/test/resources/scripted_real/` 冻结了四条声明式源（无极书院/手机看书/阅读书屋/网阅小说）的真规则串
与真响应，合成源退为编排层补充、不再顶位（旧的语料债由此偿还）；含 JS 的重源仍走真机临时验证
（见文末第 7 项），不转永久夹具。真机上的 HTTP
行为（真实 headers、重定向、软 404）与网络竞态不在 JVM 测试覆盖范围内（gbk 的字节解码路径
已由 `BookSourceNetworkTest` 锁住），因此以下七条只能人工确认。

### 1. 纯声明式真实脚本源可搜索

前置：导入一条**不含任何 JS**（原文里没有 `<js>`、`@js:`、`,{"js":…}`）的真实脚本书源。

1. 搜索页输入关键词 → 聚合进度里**看得到这条源**（阶段一它不进候选）。
2. 结果条目可点进详情页，书名/作者/封面与站点网页一致。
3. 反例判据：结果全空**且零提示**是错的——规则解不动必须抛类型化失败并显示出来（规格 §12）。

### 2. 脚本源加书架 → 目录 → 正文全链路

1. 从第 1 项的搜索结果「加入书架」→ 目录加载完成。
2. 目录挑一个**多页目录**的站点，翻到最后一章：章节总数与站点目录页合计相符（验 `nextTocUrl` 链，
   含数组形态）；触顶截断（`MAX_TOC_CHAPTERS`）应只在真超上限时出现，且日志记下截断。
3. 翻开一章正文：分页站点（`nextContentUrl`）必须**拼完整**，不缺后半、不串进下一章。
4. 反例判据：正文只有第一页 = 翻页链断；正文一路涨到 50 页且内容重复 = 回环防护失效。

### 3. 含 JS 的脚本源报的是「需沙箱」这句真话

> **2026-09-09 起限定适用**：执行器已在仓（见下一段清单），装配齐的路径不再报这句——本条现在只对
> 「没装配执行器」的构建成立；报「需沙箱」与报「脚本执行失败」的分界改由下一段第 1、3 条验。

1. 导入一条含 `<js>` 或 `@js:` 的脚本源，搜索并翻开它给出的那一章/那一个字段。
2. 期望提示属于「需要脚本沙箱执行器」这一类（`JsEvaluationPendingException` 的消息），
   **不是**「当前书源已失效」（会把用户支去重导一条本来好的源），**也不是**静默空结果。
3. 同一源里不含 JS 的字段仍应正常解出（声明式部分可用是本轮的验收口径）。

### 4. gbk 站源不乱码（charset 选项显式字节解码）

> 取文层的字节解码已由 `lib_ebook_api` 的 `BookSourceNetworkTest` 在纯 JVM 下锁住（假客户端在
> `EncodingInterceptor` 之后回 GBK 原始字节）；本项保留人工确认真实站点的表现。

1. 挑一条 `,{..., "charset":"gbk"}` 的老站源（或自己补一条）搜索并读正文。
2. 期望书名与正文**无乱码**；`EncodingInterceptor` 把响应头强改成 UTF-8 不影响这里（取文走
   `bytes()` + 显式 `String(bytes, charset)`）。
3. 反例判据：整页生僻字乱码、或替换字符 `?` 连片 = 走了 `body.string()` 的隐式解码。

### 5. `<,{{page}}>` 分页真实源验证（规格 §6.4 / §11-7 的 2c 债）

1. 找一条页码写成 `https://x/s<,{{page}}>.html` 这类形态的源，翻到第 2、第 3 页。
2. 期望请求的 URL 与站点实际分页地址逐字相符（首页不带页码段、其余页带）。
3. 这是本仓规定而非上游实证：若真实源形态与 §6.4 的读法不符，改**规格 + 实现 + 用例**三处，别只改代码。

### 6. 原生源回归（桩删除不碰原生路径）

1. 书城首屏 → 下拉刷新 → 搜索 → 详情 → 目录 → 正文 → 离线下载，全部与改动前一致。
2. 阅读器内换源、断网读已下载章节正常。
3. 任一环节异常都属回归：2d 只删了脚本侧的桩并新增分岔，原生分支的语义零改动。

### 7. 书城接线（2e）的装机验证项

1. 导入一条含 exploreUrl 的脚本书源 → 书城右上角切换器出现它 → 选中：分类胶囊换成该源的
   exploreUrl 条目（原生源的 kinds 不再显示）。
2. 点脚本源的分类胶囊 → 分类选书页出书（走 `ScriptBookParser.getKindBook` 的 URL 规则串渲染）；
   该页翻页与「到底」判定同原生。
3. 该源成为默认源后杀进程重启：首帧可能先显示内置原生源（assets 猜测），随后被纠正回脚本源
   ——纠正前后的书库内容都各自成立，不闪退、不混源。
4. 「已启用 Y 个」计数与切换器条数一致（2e 起无差集）。

## 人工装机验证清单（:js 沙箱执行器，2026-09-09）

> **设备侧已跑通两轮**：`:lib_book_source:connectedDebugAndroidTest` 16 例（`QuickJsBridgeTest` 12 +
> `SandboxConnectionTest` 4）在 Pixel_8 AVD / Android 17 上全绿；**2026-09-10 在 IR-Device 实机 /
> Android 11 复跑一轮，16 例同样全绿**（真内核 + 真跨进程在另一 OS 版本上复证）。它锁住的是「真内核 + 真跨进程」这一层：
> 死循环被中断器打断、堆超限按「内存超限」归类而不是撞成普通运行时失败、深递归以栈耗尽结束而**进程还在**、
> 白名单外能力就地拒绝、bind → execute → 回调 → 断连自动重启，以及 host 回调发起方的 uid 确实落在
> 隔离区间。JVM 侧锁住的是「协议与判据」：`:lib_book_source` 全量用例覆盖跨进程契约的编解码、限值与
> 失败档案、host 白名单导出、守门客户端的准入与限流、回调路由与嵌套求值、纯计算的真实向量。
> **两侧都锁不住下面六条**（与小节 1~6 一一对应；小节 7 是临时验证的登记项，不属此列）：release 混淆下的 `.so` 加载、真机型上病态脚本的
> 退化路径、Hilt 接线（转子与客户端是否同一对象）、抓包层面的凭证与私网边界、真实站点的脚本行为与
> 请求频度，以及 `:js` 的常驻与功耗。

### 1. release 包里 .so 能加载（混淆 + 仅 ARM64）

装 `assembleRelease` 产物（构建期已核对：release 包内只有 `lib/arm64-v8a/libebook_js.so`，debug 另带
`lib/x86_64/`；**2026-09-10 复跑 `assembleRelease` 再次核实**：APK 内 `libebook_js.so` 仅 `arm64-v8a`
一份，dex 内四个 native 方法名与 `HostDispatcher` 描述符在，llvm-nm 确认 release `.so` 导出四个 JNI
符号与 `JS_Eval`），打开一条含 `@js:` 的脚本源并搜索。期望出结果。失败形态有两种，必须分清：
`UnsatisfiedLinkError` / 脚本段全报执行失败 = keep 规则缺；报「需脚本沙箱执行器」= Hilt 没装配上（第 3 条）。

**产物是未签名的**（`module_app/build.gradle.kts` 没给 release 配 `signingConfig`，
`assembleRelease` 出 `module_app-real-release-unsigned.apk`，直接 `install` 会被系统拒），
装机前先自签：`apksigner sign --ks ~/.android/debug.keystore module_app-real-release-unsigned.apk`。

混淆侧的名字面已在构建期核过，不必重复验证：release 的 `mapping.txt` 里 `HostDispatcher` 与
`QuickJsNative` 类名未改，`handle(String,String)String` 仍是原名，`nativeCreate`/`nativeEval`/
`nativeReset`/`nativeDestroy` 四个名字也在 release dex 内（`FindClass` 用的
`Lcom/ebook/source/sandbox/HostDispatcher;` 描述符同样在）。复核时别只查 `mapping.txt`：
四个 native 方法**不在**里面——AGP 自带的 `-keepclasseswithmembernames class * { native <methods>; }`
不改名就不写映射行，dex 里有名字为准。**本条剩下的只有真机上「`.so` 装不进进程」
这一种失败**——它没有任何构建期信号，只有装机能判。

### 2. 恶意/病态脚本不打穿 App

三类失败档案本身已由 `QuickJsBridgeTest` 在设备上锁住（死循环→超时、一路分配→内存超限、
深递归→栈耗尽**且进程还活着**，后两条各追加一次真求值断言进程未亡）。这里要人工确认的是
**用户看到的那句话**与真机型行为：

自己写一条源：`content` 规则为 `@js:while(true){}`、再一条 `@js:let a=[];while(1)a.push(a);`、
再一条 `@js:function f(){f()}f()`。期望：分别得到「执行超时」「内存超限」「栈溢出」三类失败提示，
App 不闪退、书架与其余源照常可用。`adb logcat` 里能看到 `:js` 进程被销毁后重新拉起。

isolated 不再需要 `dumpsys` 手工核对：`SandboxConnectionTest` 在 host 回调里读发起方 uid
（`Binder.getCallingUid()`），Android 14+ 用 `Process.isIsolatedUid` 判是否落在隔离区间。
**剩下的机型项是退化路径**：机型不认 isolated 时的处理**必须日志可见**，静默降级算不合格。

**恶意脚本测试集（四类攻击）的设备侧归属（登记项）**：JVM 只能断言协议与判据，跑不了真内核，
故死循环、内存耗尽、无限递归三类在**真内核 + `isolatedProcess`** 下的执行属
`./gradlew :lib_book_source:connectedDebugAndroidTest`（或人工装机）项——`QuickJsBridgeTest` 已分别
以「超时中断」「MEMORY 归类」「STACK 且进程还在」锁住；代理滥用一类不依赖内核，其脚本面向入口的
拒绝判据由 JVM 锁住（`JsCallbackProxyTest`，以及生产装配 `SandboxScriptJs` 真入口的
`SandboxScriptJsTest.白名单外的 host 被拒且不发出请求`——白名单外 host 一律被拒、零外呼、不烧配额），
地址判据（内网/混淆写法/DNS 重绑）见 `JsNetworkGuardTest`，真机抓包层面的「不出私网、不带凭证」
按本节第 4 条验。四类均已有既有断言覆盖，本仓不另立重复用例。

### 3. 装配转子是同一个对象（JVM 测锁不住的那条）

在含 JS 的源上跑通一次详情→目录→正文。期望：**没有**「主进程没有正在进行的脚本任务」这句。
出现它即 `provideJsSandboxHost` 里转子与客户端不是同一份（不是脚本或站点的问题，改规则没用）。

### 4. 沙箱请求不带凭证、不出私网

「不带凭证」半句已由 JVM 锁定：`SourceNetworkExitTest` 断言沙箱/取文两路派生都不往拦截器链上添任何东西
（附 `Authorization` 的拦截器就住在那一层），base 按生产口径是无 token 的 `@Named("source")` 纯净客户端。
抓包（或 `adb shell dumpsys netstats`）仍值得做一次端到端确认：脚本 `java.ajax` 发出的请求无 `Authorization` 头、
无本 App 的 cookie。**「不出私网」仍是设备侧项**：对 `127.0.0.1`/`192.168.x`/`10.x` 的脚本请求被拒且日志给出拒绝原因。
顺带确认源 host 白名单：脚本请求一个规则里没出现过的第三方 host，应被拒并明示。

**本条只验脚本自己发起的外呼**（`java.ajax`/`load`/`post`/`responseCode`）。URL 选项 `js` 改写出的地址
从取文出口发出（ADR-0058：与沙箱同出一个派生点、同样不带凭证，但**不带**私网/白名单判定——LAN/IP 直连源
继续可用是首合并的既定口径，不是漏验），本条验不到它的私网边界；要验就单独记一条
「脚本经 `js` 选项让取文层去打内网」的实验，把结果写回结论里。

### 5. 真实源覆盖：62% 含 JS 的那一批到底能跑多少

挑 5~10 条**已知含 JS** 的社区源（登录类除外）逐个搜索 + 打开一本书读正文。记录：成功数、失败原因分布
（超时/内存/白名单/内核 ReferenceError——`jsLib` 缺失会落在这里）。已知必然跑不动的一类：依赖
`java.ajaxAll`/`java.connect` 的源（批量外呼与「跟随重定向取真实地址」未实现，垫片只留了可诊断的
拒绝桩，一调即 `UNSUPPORTED_API`）。
这是白名单定版与限值调校的唯一实测反馈来源，结论回填规格 §11 对应条目。

### 6. 进程与功耗

读 20 章正文，观察 `:js` 进程是否常驻、有无反复冷启动（`dumpsys activity processes`）。
若冷启动开销在慢机型上明显，登记为「执行器复用策略待调校」，不就地改成常驻。

### 7. JS 重源真机临时验证（登记项：验完即删，不落永久夹具）

**2026-09-10 已执行并跑通。** 从社区语料（642 条）取 `📂网阅小说`（`bookSourceUrl = https://book15.net/`）
的 `exploreUrl`——一个完整的 `<js>…</js>` 发现页脚本（函数式构建条目数组、字典查表、循环拼接、
读外层注入的 `infoMap`、无任何 host 调用）——经 `JsRuntimeBridge` 在真机（IR-Device / Android 11）
上交给真 QuickJS 内核求值。两条断言全绿：`infoMap` 指定「男生频道」时产出 1 个频道选择器 + 7 个
分类条目（`default` 为男生频道、首个分类 `玄幻奇幻` → `/books/list-t-3.html?page={{page}}`、末个
`历史军事`），`infoMap` 无该键时回落「小说排行」产出 1 + 3 条（`总人气榜`…`周人气榜`）；
原始返回值与规则预期逐字相符。该用例是**临时**的：跑通后即删除，未提交、未留夹具。

**这类源一律走「真机临时验证」，不转金标准离线夹具**：JS 重源的实测站会失效（域名过期、规则随
站点改版），把载荷冻成永久夹具只会在若干月后变成一条永远红、没人能修的用例。可复现的那一半
（协议、判据、限值与垫片语义）已在 JVM 侧锁住；真源 JS 的独特价值只在「真内核跑得动这一类脚本」，
那是一次性证据，不是回归资产。需要重跑时照本节的法子重写一份临时用例即可（`QuickJsBridgeTest` 的
`assumeTrue(QuickJsNative.loaded)` + `JsRuntimeBridge` 形状；用例名不带空格）。

## 人工装机验证清单（书城分类区块与脚本形态发现页，2026-09-10）

> 同日两处修复各有一半已被 JVM 锁住（`ExploreUrlFormatTest` 断言 `<js>` 串切出**空清单**，
> `ScriptRealSourceGoldenTest` 用真番茄载荷同时锁「切零条目」与「词法登记 `EXPLORE_URL_SCRIPT`」）。
> 装机要确认的是**另一半**：这条源在真 UI 上现在长成什么样——切分与登记都正确，页面仍可能以另一种
> 方式难看（整页没有分类胶囊 vs. 一堆空区块），而这只有 Compose 真渲染才知道。

1. **导入 `番茄（发现）`（`bookSourceUrl = https://fanqienovel.com`）并在书城选中它**：期望分类区
   **一条胶囊都没有**，页面进「该源暂无分类入口」一类的空态，不闪退、不转圈不停。
   修复前的真实表现是 105 条空标题条目 → 105 次 `404：https://fanqienovel.com/<JS 源码行>` →
   `LazyColumn` 抛 `IllegalArgumentException: Key "" was already used` 崩在主线程。
   顺带确认其余四条链路没被连带砍掉：同一本书在该源下仍可搜索、开详情、看目录、读正文。

2. **重复/空 `kindName` 不再撞 key**（`BookstorePage` 的分类区块已改成
   `itemsIndexed(kindBooks, key = { index, _ -> index })`）：找一条 `exploreUrl` 里两个条目都没写
   `名称::` 的源（文本格式的裸 URL 行即如此），书城分类区应照样渲染。期望：区块正常出书，
   滚动与换源/下拉刷新无异常。
   **本条同时是第 1 条的回归保险**——key 含位置之后，空标题条目本身不再崩，因此若哪天 `<js>`
   识别被改动、条目重新漏进切分，症状会从「崩溃」降级成「一堆空区块」，只能靠肉眼发现。

3. **该源的导入报告**：`EXPLORE_URL_SCRIPT` 这条能力警示**目前不会出现在任何 UI**（`ScriptUnsupported`
   是 `internal`，逐项上 UI 是已登记的遗留项）。导入后不必去找它，也不要因为「没提示」判本轮修复失效。

## 人工装机验证清单（阅读器上下滚屏翻页方式，2026-09-13）

块总数落定与哨兵解析、章间衔接、进度上报口径、失败块不塌陷由 `ReaderScrollControllerTest`（11 例）锁住；
加载去重与三态由 `ReaderPageStoreTest`（5 例）锁住；块高取实测行底部由 `ReaderBlockMetricsTest`
（4 例，纯函数）锁住；单选行的深浅色取色由 `ReaderTurnModeRowRenderTest` 锁住（探针已抽成 `ReaderRenderProbe`
与 `ReaderChromeThemeRenderTest` 共用）。**`ReaderPagerControllerTest` 一个用例都没改且原样通过**（7 例），
即本次抽出加载仓库对翻页行为零影响。`module_book` 全量 102 例、`:module_app:assembleRealDebug` 与
`assembleMockDebug` 均通过。以下只列自动化够不到的**设备项**。

1. **滚屏手感**：竖向自由滚动顺滑、fling 正常、**块与块之间既无缝隙也无叠行**。有缝说明块高不是排版实测值
   （`ReaderTypesetter.measureBlock`）；叠行说明块高大于实测值。这是本轮最该盯的一条。
2. **跨章连续**：往下滚过本章末块，紧接着出现的是下一章标题与正文（不再有「下一章」链接项要点）；
   往上滚过本章标题则接上一章末块。章界处若出现「列表到底了」的感觉，说明相邻章没被物化。
3. **接章无感**：进入某章即物化相邻两章，故未下载章节走网络时章界附近应已预热完；若章界处停在加载态，
   看 logcat 是相邻章正文还没抓回来（网络慢，可接受）还是压根没发请求（物化没触发，是缺陷）。
4. **模式切换落点**：左右翻页读到第 5 屏 → 设置面板切「上下滚屏」，落点应在同一段字附近；再切回来同样。
   偏了说明换算读到的 `pageLineCount` 不是重分页前的旧模式值，或换算用错了行数。
5. 字号/背景/亮度在滚屏模式下照常生效；改字号后重新分块且落点不丢（由 `LaunchedEffect(typesetter)` 接力）。
   再补一次「改字号后停在末章触发追更」：追更后的重分页必须用新字号（本轮把 `syncAtTailChapter`
   的捕获改为 `rememberUpdatedState`，旧写法会把首次组合的 `typesetter` 钉死）。
6. **点击与按键**：左右三分区点一下滚一屏（受「点击翻页」开关控制）、中间三分区唤菜单；音量上下键滚一屏
   （受「按键翻页」开关控制）。竖向拖拽必须交给 LazyColumn 的惯性与 fling，不得与点击判定打架。
7. **杀进程重进**应停在滚屏模式上次那一屏——偏移一屏即「`(章, 块)` ↔ 扁平 item 序号」的映射在控制器与
   容器两侧算得不一致；偏移若干屏则是章段展开时按 key 锚定失效（key 重复，或把扁平序号写进了 key）。
8. 深浅色切换：设置面板新增的「翻页方式」单选卡随 chrome 层走深浅色，正文块不受影响。
9. 两种方式的「没有上一页/没有下一页」提示分别在**整本书**首、书末出现（章首章末是接相邻章，不提示）。
10. 独立模块模式（`gradle.properties` 的 `isModule` 临时改 `true`，验完改回）下阅读器能正常起来
    ——两份 Manifest 口径未动，应无影响。

## 人工装机验证清单（内容仓库目录名派生 + 滚屏加载收敛，2026-09-13）

两处缺陷与修法见 ADR-0038 与 `ReaderPageStore` 类 KDoc。目录名派生与它的三处症状（对账误删、册数少算、
连带删除）由 `BookStoreTest`（16 例）锁住；往返滚动不重复请求已读块、块自请求兜住预取覆盖不到的块由
`ReaderScrollControllerTest`（11 例）锁住；保留集裁剪只有翻页一端做（滚屏一端已删，理由见 `ReaderPageStore`
类 KDoc），故 `ReaderPageStoreTest`（6 例）与 `ReaderPagerControllerTest`（7 例）原样通过。
以下只列自动化够不到的**设备项**。

1. **重启不丢缓存**（本轮主症状）：读一章网络书 → 杀进程重进 → 同一章应直接出正文，logcat 里不再有该章的
   正文抓取。也可在重启前后各跑一次
   `adb shell run-as <包名> find files/books -name 'c*.txt'`，**章文件数不得减少**；新目录名应是 32 位
   十六进制（`files/books/<md5>/cNNNNN.txt`），旧的 `files/books/https:/…` 在改后首次启动被对账回收。
2. **缓存管理页册数**：设置 → 缓存管理，「书籍内容」那行的册数应等于书架上的书目数（旧布局下所有网络书
   共用一个 `https:` 顶层目录，被数成 1 册）。
3. **回滚不闪加载态**：上下滚屏往下读 5～6 屏再滚回来，已读过的块应直接是正文、不出现转圈。
4. **fling 落定后出正文**：快速甩动滚到远处，落定那一屏应在片刻内出正文（块自请求兜底）；甩动过程中
   允许短暂加载态。若落定后长时间停在转圈，说明块的 `LaunchedEffect` 没接上 `ensureLoaded`。
5. **删书与「强制刷新缓存」仍失效正文缓存**：`cacheMarker` 改成按派生目录名匹配，这条是它的回归项——
   对某章强刷后，已打开的阅读器不得继续供给旧正文；删书后章文件目录应被清掉。

## 人工装机验证清单（书架网络书目录重抓阶段 1，2026-09-13）

判定口径与整笔放弃的取舍见 ADR-0039。前缀判定（含「本地有洞仍能追加」「缺掉的章不被补回来」
「相对顺序不一致判分叉」）由 `ChapterTocDiffTest`（14 例）锁住；序号不撞车、时间戳的写与不写、
失败不动库、事件只在追加时发由 `BookRepositoryChapterSyncTest`（18 例）锁住；
`final_refresh_data` 只动那一列由 `BookInfoDaoTest`（3 例）在真实 SQL 上锁住。
`lib_book_common` 全量单测与 `module_book`/`module_find` 编译均通过。以下只列自动化够不到的**设备项**。

1. **追加后不读错章**（本轮最该盯的一条）：挑一本已下载过若干章的网络书，等它出新区间后进详情页触发
   追加，然后翻回**追加之前**就已缓存的章节 —— 正文必须与追加前逐字一致。读到不同内容说明序号被重排
   错了，而它不报错也不闪退。
2. **真书进详情页看到「已更新 N 章」且目录变长**：末章应是新抓到的那一章，目录抽屉里能翻到它。
3. **断网进详情页**：不弹任何错误、不显示「加载失败」、本地目录照常可读、能正常进阅读器。
4. **读到末章能继续翻，且位置不变**：两种翻页方式（左右翻页 / 上下滚屏）都要试 —— 追加成功后
   停留的那一屏不得跳走，滑条与「共 M 章」的分母要跟着变。
5. **限频真的生效**：5 分钟内反复进出同一本书的详情页，抓包/网络日志应只出现一次目录请求。
6. **分叉提示条**：拿一本会把章节 URL 规则改掉的源（或临时改书源规则）制造分叉，详情页应出现
   「目录结构已变化，请换源或重新导入」，且这本书**仍可正常阅读**、本地目录一字未变。

## 人工装机验证清单（上下滚屏改跨章连续，2026-09-13）

模型与三条硬约束见 ADR-0037 决策 5 与 `ReaderScrollController` 类 KDoc。章段物化、扁平序号与 `(章, 块)`
双向映射、锚点存语义值故上方插入不动进度、哨兵落点解析与补报、标题项与首块之间来回不重复写进度、
保留集按章距裁剪由 `ReaderScrollControllerTest`（19 例）锁住；「本章末块 → 下一章标题 → 下一章首块」的
列表结构、章界链接项不再存在、容器重新进入组合时不把进度写到列表首项那一章、块高未知时占位不塌陷由
`ReaderScrollSeamlessTest`（3 例，Compose 渲染）锁住。`module_book` 全量 115 例、两个 flavor 的
`assembleDebug` 均通过（唯一的 lint error 仍是 `BookShelfPage.kt:117` 的存量问题，本轮文件零条目）。
以下只列自动化够不到的**设备项**。

1. **章段展开时画面不动**（本轮最该盯的一条，也是唯一依赖平台行为的一条）：在章界附近慢慢滚，相邻章由
   一个占位块展开成整章的那一刻，正在读的那一屏**不得有任何位移或闪跳**。位移说明 LazyColumn 的按 key
   锚定没生效——先查 item key 是否唯一、是否误把扁平序号写进了 key。
2. **fling 跨章不停顿**：从本章中段用力甩到下一章，动量应一路带过去，不在章界断掉、不需要「再点一下才继续」。
3. **往回滚出 ±2 章才重新加载**：连续往前读 5 章以上再一路滚回起点——锚点章 ±2 之外的正文已被裁掉，
   滚回去时会短暂转圈再出正文；±2 之内必须直接是正文、不转圈。
4. **杀进程重进落点不变**：停在某章中间某一屏（含跨章滚动之后的落点），杀进程重进应回到同一屏。
5. **跳转入口都落到正确的章与屏**：目录跳章、进度条跳章、底栏「上一章/下一章」按钮在滚屏模式下都经
   `gotoPage`；跳章后落点应是该章标题项（能看到章名），不是标题已滚走的正文。

## 人工装机验证清单（找书/书架条目三行重设计与加书架写事务，2026-09-19）

条目形态的口径（三行 = 书名 / 简介（无简介才回落末章）/ 作者+书源、卡片等高只在同一列表内、
形态分派走纯函数 `searchBookInfoRows`/`shelfInfoRows` 再各走各的 Composable）见 ADR-0006 的共享设计语言
与 `BookItemLayout` 的 KDoc；`origin` 必须露出、形态随页面定这条写在 ADR-0016。

自动化侧已锁：`BookItemLayoutTest`（9 例，含 76dp 档的行数阶梯与 1dp 余量边界）、`SearchBookItemTest`
（`listBlurb` 回落与行数分派 8 例）、`ShelfItemRowsTest`（书架侧 4 例）、`JsoupBookParserSearchTest`
（3 例：原生解析器补 `desc`、重复 `noteUrl` 不丢条目）、`BookRepositoryTest` 里新增的
`addToShelf 把整个条目收进一次写事务并在提交后才发事件`（加书架四张表一笔提交、事件在提交后发）。
`testDebugUnitTest` 全模块通过，`module_find`/`module_book` 各连跑 10 轮无红（两条时序敏感用例已各自根治）。
以下只列自动化够不到的**设备项**。

1. **书城首页横排卡封面 101×123 的裁切能接受**（本轮定的取舍）：这一档**刻意不等比**，`Crop` 会从封面
   上下各啃掉约 6dp。挑一本把书名与作者印在封面底边的书进书城首屏，看那一条是否缺得难受——若难受，
   替代档是 92×123（不裁但窄 9dp）与 101×135（不裁但整行高 12dp），两个都已被否过一次，改回来要有新理由。
2. **加书架图标的可点性与误触率**：图标是浮在正文列右上角的覆盖层，命中框 24dp（与字形等大，不外扩）。
   ① 点图标要点得中；② 点在图标外圈那圈空白时应落在整张卡上（进详情），不该被图标吃掉；
   ③ 已加过的书显示 Check，**看得出它是点不动的**（禁用态只有 38% 前景色这一条线索，没有别的标记）。
3. **加书架之后立刻进书架**（写事务那条改动的现场）：从搜索结果/书城点加书架，随后马上回书架——
   那本书要在架上、能进阅读器打开、目录不为空；连点几本不同源的书再回书架同样要看得到。改前的窗口是
   「书架行已在、章节还没写完」，读到的是空目录（不报错、只是点开是空白）。
4. **三行条目的行距与密度**（搜索结果页与分类选书页共用 `SearchBookItem`）：长简介**满 3 行后省略、
   不溢出卡片**；无简介的书回落最新章节；作者/书源两个字段都缺时底行留空槽、不跟着涨。
   系统字号放大一档再看：中间区行数应自己减到 2 行甚至 1 行，**不许把底行顶出卡片**。
5. **书架条目的两档形态**：三行书（有读至 + 作者/章数）与两行书（刚导入还没读过的）混在同一列表里时，
   同列表内卡片仍严格等高、两行那条的第二行垂直居中；「读至」只有 1 行，长章名要省略而不是换行撑高。
6. **书源贴右**：底行作者靠左、书源贴卡片右内边距；长源名截在自己的 120dp 内，不把同行作者压成 0 宽。

## 人工装机验证清单（UI 一致性修订，2026-09-30）

本轮把「空态 / 失败态」统一成一个共享组件 `EmptyState`（`lib_book_common` 的 `com.ebook.common.ui`），
顺手收掉了若干尺寸与形态漂移。口径与理由见 ADR-0042（空态语言）与 ADR-0041（跨模块能力注入）。

自动化侧已锁：`EmptyStateTest`（3 例：主副文案与动作槽渲染并回调、只给动作文案不给回调时**不**渲染动作、
副文案空串不留空槽；这是 `lib_book_common` 的**首个** Compose 测试，该模块此前零 Compose 测试基建，
本轮补了 `isIncludeAndroidResources` + compose ui-test 依赖）；`BookItemFrameTest`（3 例，锁「三行书条目」
共享外壳的契约：动作槽有无不改卡片高度（恒 96dp = 列高 76 + 上下各 10）、动作槽为 null 不渲染、
底行右列空串不渲染；见下方评审修补一节的来历）；全仓 `testDebugUnitTest` 1327 例通过
（lib_book_source 596 / lib_book_common 342 / module_book 143 / module_me 100 / module_find 62 /
lib_ebook_api 37 / lib_ebook_db 35 / module_login 8 / module_main 4），手写代码编译无新警告
（仅 TheRouter/KSP 生成文件有既有的 unchecked cast），`module_app:assembleMockDebug` 通过。
书架那侧另由 `BookShelfBodyRenderTest`（4 例）锁住首帧判据——落定前不画空态 / 落定后画 /
拿不到宿主回调不画动作 / 只剩"解析中"行不画空态（为此把列表区抽成 internal 的 `BookShelfBody`）。
以下只列自动化够不到的**设备项**。

1. **书架空态（新）**：首启，或删完最后一本书（入口是**条目长按 → 详情页 → 「移出书架」**，
   不是长按直接弹删除框）→ 应出现线性图标 +「书架还是空的」+「去书城找书」；
   点它应**切到书城 Tab**（不是新开一个页面、也不是压栈）。**反例要一起验**：把 `isModule` 临时改 `true`
   独立跑 module_book，此时宿主没有书城 Tab，空态应**不显示**那个按钮（不能留一个点不动的按钮）。
   另：只剩"解析中"占位行时不该显示空态文案。**该占位行的可见窗口很窄（2026-10-01 核对代码确认）**：
   它只覆盖单文件 `importer.import()` 那一段（`LocalImportCoordinator` 进前加、`finally` 里摘），
   而导入页全程压着模态遮罩（`LoadingView` 吞掉全部指针事件，顶栏返回箭头点不动）——只有在遮罩
   还转着时**按系统返回**离开导入页（批次跑在协调器的进程级作用域，页面走了照跑）才看得到；
   小文件窗口只有几十毫秒，**装机不易复现**。JVM 侧由 `BookShelfBodyRenderTest` 的
   "只剩解析中占位行时不画空态"锁住。（原文写"导入落库前的几秒"，与实际窗口不符，据此更正。）
   **有书用户冷启动不得先闪一帧空态文案**：书架列表首帧还是 `list` 初值（空表），空态只在首轮
   刷新落定后才画（`BookShelfPage.initialLoadDone`）；实况应是首屏直接出列表，中途不出现
   「书架还是空的」。反例（该看到空态的）仍要看到，别把守卫做成"永远不显示"。
   **已实测（2026-10-01 录屏逐帧，real 装机）**：空白窗口约 100ms（0.85s→0.95s），期间顶栏与
   底栏都在、列表区无任何文案，1.00s 列表就位——守卫生效。该窗口**没有刷新转圈**，且这不是缺陷：
   M3 的 `PullToRefreshBox` 指示器靠 `isRefreshing` 触发 `animateToThreshold()` 动画才进入可见位置，
   本地查询几十毫秒就把它翻回 false，动画没来得及完成。故这一段在实机上就是"纯黑"，不闪不噪。
   **空态本体也已实测（2026-10-01，real 装机，用户确认）**：删完最后一本后出现线性书本图标 +
   「书架还是空的」+「去书城挑一本，或用右上角导入本地书」+ 文字按钮「去书城找书」，整块在内容区
   居中、不被顶栏压住；点它**切到书城 Tab**、底栏选中态跟随；`isModule = true` 独立跑时该按钮不出现。
2. **登录 / 注册按钮等高**：登录页主按钮原为 56dp + 16sp，其余认证页 52dp + 14sp。来回切登录↔注册，
   主按钮高度与字号都应**不再跳动**。**已实测（2026-10-01，装机，用户确认）：无跳动。**
3. **条目小字变深**：书架条目与搜索结果的「作者 · 共 N 章 · 书源」原本用 `outline` 描边色，
   实测浅色下对比度 4.44:1（不过 WCAG AA 的 4.5:1），现改为 `onSurfaceVariant`（9.11:1）。
   看是否**过重**、与正文的层次是否还在；深色模式一并看。
4. **空态不再用位图插画**：我的评论、书源管理、下载管理、下载中心（书不在架）四处的空态从
   `lib_common` 的 3D 彩色插画换成线性单色图标。重点看**我的评论页**：原先插画里烤死了一句
   「没有任何数据」，与下方 title 语义重复，现在应只剩自己的一行主文案 + 一行提示。
5. **失败态三合一**：书籍详情（行内）、下载中心、重试按钮在各页都应是
   图标 + 「加载失败」+ `TextButton`「重试」。原先「加载失败，点击重试」是整行文字可点，现在有按钮了。
   **已实测（2026-10-01，real 装机，详情页断网）**：CloudOff 图标 + 主文案「加载失败」+ 副文案
   「网络好像不太稳定」+ 文字按钮「重试」，主文案**无**「请重试」；同屏保留「加入书架 / 开始阅读」
   且「开始阅读」为禁用态（`BookDetailActivity` 的失败态是 `canRead = false` 的既有口径，属预期）。
   下载中心二级页那一档真机不可达（`loadSelection` 只对 Room / 章文件 IO 异常落 Failed），
   其文案由 `BookScreensRenderTest` 的断言锁住。
6. **阅读器纸面两态（本轮唯一没有测试覆盖的新组件）**：新抽出的 `ReaderPaperState` 在**左右翻页**与
   **上下滚屏**两种模式下各走一遍——① 加载中转圈（26dp / 纸面色 35% 透明）；② 断网或坏源触发失败态
   （CloudOff 40dp + 「获取数据失败！」+ 自绘胶囊「重试」）。两模式的观感必须一模一样，
   且四档纸张色下配色都要跟手（这一层刻意不随深浅色切换）。
7. **对话框**：取消下载、批量下载、无法导入、文件访问权限、删除评论 五处补了标题；
   导入判重框的「继续添加」与阅读器「加入书架」确认框的主动作都从胶囊实心 `Button` 改为 `TextButton`
   （M3 里对话框主动作本就是文字按钮，此前两处与全仓其余对话框不一致）。逐个打开看排版与按钮形态，
   破坏性动作（删除/清空）应仍是 `error` 色。浅/深色各看一遍。
8. **弹层左右留白**：缓存明细弹层、书源导入预览弹层的水平内边距 24dp → 16dp（与换源面板对齐）。
   看内容是否贴边难受。
9. **卡片密度变紧**：设置页 / 缓存页 / 关于页的区块间距 20dp、24dp → 12dp；我的页头部左右 20dp → 16dp；
   关于页里的协议/文档页（`DocActivity`）横向内边距 20dp → `CommonUiTokens.pagePadding`（16dp）。
   这是**跨 Tab 密度对齐**（原先书城 12dp、我的 20~24dp）。切 Tab 时应不再有密度差，但单页看起来会**更紧**——
   若觉得挤，改 `CommonUiTokens.sectionSpacing` 一处即可全模块跟随。
10. **详情页封面比例**：100×145（≈0.69）→ 100×133（3:4）。挑一本把书名/作者印在封面底边的书，
    看底边那一条是否**不再被裁**。
11. **图标风格**：阅读器「更多」菜单里的刷新图标从实心改为描边（其余三项本就是描边）。
    另：本轮**未改动**书架顶栏的实心 Add/Download 与底栏图标——它们与基类工具栏的实心返回箭头同属
    「导航/工具栏用实心、其余用描边」的既有分布，这条规律**尚未写进文档**，若认可则补进共享 UI 的 KDoc。
12. **阅读器章节步进按钮的禁用透明度**：目录抽屉里的上/下一章按钮禁用态前景色透明度 0.32 → 0.38
    （与同批面板里字体/亮度滑块的禁用灰取同一个值）。切到首章 / 末章，看那两颗按钮的"灰"
    与相邻控件是否一致、是否仍看得出不可点。
13. **书城首帧留空的时长**：冷启动 / 切到书城 Tab 时，`LibrarySourceState.Unknown` 那一段是
    标题栏照画、下方整片留空（默认源要等 Room 答复才定，页面那一刻还没有结论——与书架空态同一条
    口径：没有结论时不画空态文案，不用 `NoSource` 兜底）。看的是**这段空白有多长**：只是几毫秒的
    不可见帧即符合预期；若肉眼可辨地停住（>0.5s），说明默认源那一路慢了，该去解决它。
    另注：书城这段**没有**转圈——它的首轮加载由 ViewModel 的 init 驱动，页面自己没有
    `LaunchedEffect { refreshData() }`（旧写法已删，见 `BookstorePage` 顶部注释），`isRefreshing`
    只在用户下拉时才为真。书架那边虽把首轮加载接在 `RefreshableList` 上，实测同样看不到转圈
    （机制见本清单第 1 条）。要不要给这两处补加载态是另一个决定（加载态说"正在等结果"、
    空态文案说"没有内容"，两者不该互相冒充），本项只登记时长观察；这条只有真机能判。
    **2026-10-01 装机走查时跳过**：用户判断未发现问题，不再单独验。

> **2026-10-01 装机走查结论（real 装机，用户确认）**：第 3、4、6、7、8、9、10、11、12 条**均未发现
> 明显问题**，不再逐条留证；其中第 6 条是本轮唯一没有自动化覆盖的新组件。第 1、2、5、13 条的结果
> 见各自条目内的实测段。至此本清单全部走完。

## 人工装机验证清单（评审修补：条目外壳上浮与书城引导态，2026-10-01）

本轮由一次提交前评审驱动，三件事：把「三行书条目」的外壳与底行从两个模块各自一份收敛成
`lib_book_common` 的共享件（`BookItemFrame` / `BookItemMetaRow`）、书城的书源引导态改用共享
`EmptyState`（原为自绘的 `SectionTitle` + 正文 + `TextButton`）、我的评论页的预览样例改从门面
`PreviewSamples` 取（纯预览、无运行时影响，不列设备项）。口径见 `docs/architecture.md` 的共享 UI 一节与 ADR-0042。

自动化侧已锁：`BookItemFrameTest`（3 例，见上一节）。`lib_book_common` / `module_find` / `module_book` /
`module_me` 全量单测与全仓 `testDebugUnitTest`（1327 例）通过，手写代码零新增警告。
以下只列自动化够不到的**设备项**。

1. **条目外壳上浮后观感零变化**（本轮最该盯的一条，属回归而非新形态）：书架列表与搜索结果页 / 分类选书页
   各扫一遍——卡片高度两页仍一致（96dp）、封面 3:4 不裁、书名单行省略、底行作者靠左、书源贴右且
   长源名截在 120dp 内。**书架页的"解析中"占位行**单独看：它不投影（`shadowElevation = 0`）、也不该
   出现点击态。判据是"与改前一致"；若发现高度或对齐变了，先查共享外壳的 `contentPadding`（10dp）与
   `start = 12.dp` 有没有被改动，而不是去调调用方。
2. **书城两档引导态的观感与入口**：删空 / 停用全部书源 → `NoSource` 档应是线性 `Source` 图标 +
   「还没有可用书源」+ 引导语 + 「去导入书源」按钮；把某条源改成解不出的规则 → `BrokenSource` 档应是
   `CloudOff` 图标 + 「当前书源已失效」+ 引导语、**没有**按钮，且顶部书源切换器仍在页面上。
   重点看**字号换代**（标题 `titleSmall` → `titleMedium`、正文 `bodyMedium` → `bodySmall`、整体居中）
   是否让这一屏更"空态"、与书架空态是否同族；以及 `NoSource` 档按钮是否仍能到书源管理页
   （`isModule = true` 独立运行时同样直达真实书源管理页）。深浅色各看一遍。

## 归档前提取的补测项（2026-10-21）

- [ ] 覆盖安装 v7→v8 迁移（按书暂停）：`paused_book` 新表 + `MIGRATION_7_8`，在真库上跑完并确认书架/队列旧数据完好、按书暂停状态跨重启保留。
- [ ] `OkHttpScriptTransport` 响应协程取消：阻塞的 `Call.execute()` 未接 `call.cancel()`，取消后仍会跑满整轮重试；`JsCallbackProxy.await` 的 KDoc 已登记该缺口。
- [ ] 下载中心 3000 章整本下发回归：启动 Intent 不携带任务列表，不触发 `TransactionTooLargeException`；运行中追加的章节由下一轮取篇。
- [ ] 书源导入预览的 `ImportPreviewSheet` 仍嵌在 `BookSourceManageActivity` 中；`formatOf` 已在 `SourceImportPlan`，但每条仍单独查一次 Room。剩余债务是把逐条查询合并成批量查询，并把 sheet 从 Activity 收进页面状态。

## 人工装机验证清单（架构深化：分页/导航/条目仓库/下载/取源收口，2026-10-22）

本轮把六处逻辑从宿主里抽成小接口模块：`ReaderPagination`（视口测量+分页切片+按行换算）、`ReaderNavigation`
（模式路由与单进度出口）、`ShelfEntryStore`（四表写入与提交后事件）、`PageWalker`（四条翻页链共用的逐页机制）、
`DownloadBatch`/`DownloadRunner`（队列策略与单章执行）、`SourceBinding`（取源结果四档 + 脚本失败层级公开）。
自动化侧已锁：`ReaderPaginationTest`、`ReaderNavigationTest`、`ShelfEntryStoreTest`、`PageWalkerTest`、
`DownloadBatchTest`、`DownloadRunnerTest`、`BookSourceManagerImplTest` 的四档路由。以下只列自动化够不到的
**设备项**——重点全在「抽出/收口之后时序与观感有没有变」，属回归而非新形态。

1. **切模式首帧不回到起点**（本轮最该盯的一条，且它推翻过一版写法）：左右翻页读到第 5 屏 → 面板切「上下滚屏」，
   新容器出现的那一帧**不得是章首、空白或转圈**——预热给的落点是按另一模式屏号直接放置的，
   允许它在下一帧被按行换算纠正到同一段字；判据是「不闪回起点」，不是「第一帧就精确」（换算是否落准同一段字由本文件
   《阅读器上下滚屏翻页方式》清单第 4 条管，那条已在 2026-09-13 验过）。
   滚屏切回翻页同样。改前的行为即如此，这条属回归：若发现切模式先闪一帧章首，说明另一侧没被 `converge` 预热上。
   顺带验进度没被另一模式盖掉：切完模式后底栏滑条与「读至」文案应与切之前指向同一屏，不无故跳数字
   （预热那侧以 `reportProgress = false` 走，本该不写进度）。
2. **杀进程重进仍回同一屏**（两种模式各一次）：预热改了控制器初始化路径，`dur_chapter_page` 的落库口径
   （只在 `onPause` 写）不应受影响；偏一屏即「`(章, 块)` ↔ item 序号」映射在容器与控制器两侧算不一致。
   再补一次「进入后立刻退出」：块数未解析时进度不得被写成 0（滚屏侧现在先报目标页码，落定后才报真实块号）。
3. **下载出队失败停在暂停态**（`DownloadRunner.dequeue` + Service 的 `Paused` 分支）：正常暂停→继续是既有路径，
   这条要制造的是「抓取成功但任务删不掉」——真机难造，可用替代判据：任一章失败重试耗尽后队列继续跑、
   通知仍是「正在下载」；若出现通知写着「正在下载」却不再有下一章推进，就是 `Paused` 收尾
   （`pauseDownload()` 置 `isStartDownload=false` 并改写通知，再 `isPause()`）没生效。按「继续」后应从队头续跑且**不重抓已成功的那章**
   （强刷任务例外：它保留 `forceRefresh`，续跑会先删章文件再抓，这是强刷语义）。
4. **移出书架把内容一并清掉**（`Removed` 事件现在**先于**章文件删除发出）：长按条目 → 详情页 → 「移出书架」，
   随后 `files/books/<该书包名>` 目录应消失（`adb shell run-as <包名> ls files/books`）；详情页应自动关闭、
   书架列表不再显示这本书。若目录留下了，只可能由启动时对账回收（`reconcileContentStore`），重启一次再看。
5. **换源后旧下载队列清空**（`replaceRows` 的 `extraWrite` 与四表同笔提交）：一本书有排队任务时换源，
   下载中心里那本书的旧任务应一次清干净、不留半截；换源失败时旧任务仍在（同进同退的另一半）。
6. **书源失效的两句提示分得开**：删掉一本书归属的那条源 → 阅读/详情应给「书源已失效」类可处置提示
   （`Missing`）；把某条原生源的 `rule_json` 改坏 → 同样一句提示，但 logcat 里应有一条 `toItem` 的解码 ERROR
   （`Broken`）。脚本书源求值失败**不得被说成「源已失效」**（当前落在通用加载失败，ADR-0046 明确本轮未按类型分流；
   若后续补了类型化 `ScriptRuleException` 提示，再改这一条）。
7. **本地书导入仍走先新后旧**：判重四处置、智能合并前缀判定各走一遍；导入中断（取消/进程被杀）后
   不留「库里有行、章文件为空」的空壳书。

> 本轮未做装机验证即登记于此。基线既有失败：`lib_book_source` 的 `DesktopJsHostTest` 4 例（桌面 QuickJS 宿主），
> 本轮未触碰该环境。（2026-10-23 修复：该 4 例实为假红——`bridgeFor` 内的 `assumeTrue` 被测试自己的
> `runCatching` 吞掉，库缺席时本应整类跳过却报成断言失败；已把桥构造提到 `runCatching` 之外，
> 缺库机器上现为 34 例全跳过。）

## 人工装机验证清单（阅读器位置单一所有者，2026-10-23）

自动覆盖见上方待办条目。
以下只列自动化够不到的**设备项**（位置改由会话持有后的回归），均未做装机验证。

1. 书架进阅读器（`OPEN_FROM_APP`）：首屏出正文，标题/滑条/顶栏书名正确；不在架时返回弹出加架确认。
2. 外部打开（`OPEN_FROM_OTHER`）：导入后直接进阅读器；首次导入落在第一章，重复导入（命中现有条目）落回该行已存的位置。
3. 异常关闭恢复（`RESUME_NOTE_URL`）：落回存储的章页；行缺失时仍提示加载失败并退出，不空白停留。
4. 进度持久化：Home/应用切换触发 `onPause` 后重进，落回离开时那一页（不是打开时的位置）。
5. 翻页 ↔ 滚屏互切：落点在同一段字附近，追更后再切一次同样不丢位置。
6. 进度滑条：拖动只出预览、松手才跳章；上/下一章按钮可用；目录抽屉高亮跟随实时章。
7. 末章追更：追加后「已追加 N 章」只提示一次，滑条与「共 M 章」分母变长，当前屏不动。
8. 换源：进度映射到新目录的当前章（不是开头），标题/滑条跟随，之后不再弹加架确认。
9. 下载入口：先把书加入书架，再进下载中心并聚焦当前读的章。
10. 评论入口：读了几章后进评论区，章节 key/章名/URL 与屏上章一致。
11. 强制刷新当前章：正文重取后仍停在同一页。
12. 本地书（`tag` 为本地源）：追更在 `BookRepository.syncChaptersFromSource` 处短路为 `NotNetworkBook`（不是会话的 `tag` 归属门），保持静默；强制刷新是 no-op。

**已知待观察（ReaderSession 接线遗留）**：

- 每次翻页都会更新 `BookReadState.pageIndex`（投影在 `uiState`），逐页重组对滚屏顺滑度的影响需装机观察。
- 非末章的进度上报会起一个立即返回的协程（当前按设计接受）。

**评审发现的既有风险（不在本轮修）**：

- `openBookFromApp` 在 Activity 重建时会重跑，而 `BitIntentDataManager.cleanData` 已在首次打开时消费掉入口载荷，
  重建后取不到数据、直接 `finish()`。页面锁定竖屏，常规旋转不触发；语言或 `uiMode` 变化会重建，
  届时会退出阅读器。
- 追更与换源的竞态：`tag` 归属门在 `syncChaptersFromSource` 之前检查，其写事务内不再复核；换源恰好落在
  两者之间时会留下孤儿 `chapter_list` 行。会话的回读守卫保护的是会话（不把旧书目录装进新书），
  保护不了数据库。

- [ ] 书源四窄面的测试替身共享载体（2026-10-24 评估，暂不做）
  —— 现状：4 个具名替身（`lib_book_common` 与 `module_find` 各一份 `FakeBookSourceManager`，
  `module_find` 的 `LibraryViewModelTest.FakeBookSourceManager` 与
  `BookSourceRepositoryLibraryCacheTest.FakeManager`）外加若干内联/匿名实现；精确数量以
  `grep -rln ': SourceResolver' */src/test` 现查为准。
  已过「≥4 个文件」的评估线，但 ADR-0047 决策 3 要求替身按测试实际调用面收窄，且拆面之后没有再出现
  持续改动证据。共享载体只有两条路：`testFixtures`（已在 `lib_book_common` 启用，并供
  `module_book` 复用 Fake DAO/书源假件）或新增 test-only 模块——把书源四面替身整体上提仍需单独立项批准。
  **重开触发条件**：再出现一次「改书源面就得集体改替身」的改动，或具名替身增至 6 份以上。
