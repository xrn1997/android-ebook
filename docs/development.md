# 开发与构建

## 1. 常用命令

在仓库根目录使用 Wrapper。Linux 和 macOS 首次运行前执行 `chmod +x gradlew`。PowerShell 将 `./gradlew` 换成 `.\gradlew`。如依赖尚未发布，开发命令按[本地联调](#lib_common-的本地联调)启用源码。

```bash
./gradlew :module_app:assembleMockDebug   # 离线样本
./gradlew :module_app:assembleRealDebug   # 自配后端
./gradlew test                             # JVM 单元测试
./gradlew :module_book:testDebugUnitTest
./gradlew :module_book:assembleDebugAndroidTest :lib_book_source:assembleDebugAndroidTest
./gradlew lintDebug lintRelease             # 普通模块，含项目依赖
./gradlew :module_app:lintRealDebug :module_app:lintMockDebug :module_app:lintRealRelease :module_app:lintMockRelease
bash scripts/check-docs.sh
```

正式验收在 `isModule=false` 下运行 `./gradlew :module_app:verifyRelease`。它要求关闭 `localCommon`，核对 `realRelease` 的实际运行时坐标、路由表和样本隔离，并构建阅读模块设备测试包。只有上游版本已发布且可解析时，干净环境才能完成这一步。签名、发版和真机确认见[贡献指南](../CONTRIBUTING.md)。

### Lint 局部豁免

以下豁免只在对应 XML 节点上用 `tools:ignore` 标注。调整相关功能时复核豁免范围，移除不再需要的标注，再运行上面的模块和应用 Lint 命令。

| 检查项 | 豁免位置 | 何时复核 |
| --- | --- | --- |
| `InsecureBaseConfiguration` | [网络安全配置](../lib_ebook_api/src/main/res/xml/network_security_config.xml) 的 `base-config` | 服务器和书源只使用 HTTPS，或构建时能列出所有 HTTP 主机时，按[网络配置边界](architecture.md#123-权限)收紧明文访问范围 |
| `ScopedStorage` | 阅读模块[集成清单](../module_book/src/main/AndroidManifest.xml)和[独立清单](../module_book/src/main/module/AndroidManifest.xml)的 `MANAGE_EXTERNAL_STORAGE` 声明 | 本地书扫描不再需要遍历共享存储时，按 [ADR-0022](adr/0022-manifest-permission-minimization.md) 同步复核两份清单 |

## 2. 工具链与依赖

- 依赖与插件版本集中在 [版本目录](../gradle/libs.versions.toml)，只有根 `settings.gradle.kts` 的 foojay 插件例外。Wrapper 固定分发包摘要。
- Gradle 守护进程按[仓库配置](../gradle/gradle-daemon-jvm.properties)选用 JVM。Android 约定插件统一 Java、Kotlin 字节码目标为 17。AGP 内置 Kotlin，额外源码目录用 `kotlin.directories.add(...)`。
- [Hilt 约定插件](../build-logic/convention/src/main/kotlin/HiltConventionPlugin.kt)仅在 Hilt 聚合处理器的类路径上约束 `kotlin-metadata-jvm`，版本跟随 Kotlin 编译器。升级后用 `./gradlew :module_app:dependencyInsight --configuration hiltAnnotationProcessorRealDebug --dependency kotlin-metadata-jvm` 核对实际解析结果。
- 界面使用 Compose，图片用 Coil。日志统一经 `Logger`，禁止记录凭据、账号请求、响应正文、路由参数和含用户输入的书源地址。排查正文抓取失败时只记录阶段和异常类型，不把章节地址写入诊断文件。

### lib_common 的本地联调

默认只从 Maven Central 解析 `io.github.xrn1997:common`，无需检出 Foundation。调试未发布的库时，将 `android-foundation` 与本仓放在同一父目录，用以下命令直接编译源码。

```bash
./gradlew -PlocalCommon=true :module_app:assembleMockDebug
./gradlew -PlocalCommon=true :module_app:assembleRealDebug
./gradlew -PlocalCommon=true test
```

开关只替换 `common`。独立的 [组合构建](../lib-common-build/settings.gradle.kts) 使用 Foundation 的版本目录和约定插件，输出留在 `lib-common-build/build`。无需复制 AAR 或发布到 Maven Local。去掉命令行开关即恢复坐标解析，不要在全局配置中常开。见 [ADR-0069](adr/0069-independent-common-build.md)。

## 3. 模块独立运行与 mock

- 集成态保持 `gradle.properties` 中 `isModule=false`。`real` 使用真实绑定，`mock` 使用本地样本，模拟书库的索引随进程重建。阅读模块设备测试在两种模式下均由 `BookTestRunner` 启动 Hilt 测试应用，使用 mock 绑定。
- 模拟书库登录后可直接在「OPDS 与备份」管理模拟凭据和导出 ZIP，无需配置服务器。模拟凭据仅供本机演示，外部阅读器接入需使用真实服务器。
- 独立调试临时将该文件改为 `isModule=true`，同步后运行所需模块，如 `./gradlew :module_me:assembleDebug`。结束时改回。不要用 `-PisModule=true` 覆盖，也不要用独立态的 `module_app` 验收。
- 约定插件仅在独立态并入 `src/main/test`、`debug-host/src` 和 `src/main/module/res`，以 `src/main/module/AndroidManifest.xml` 替换常规清单。新增页面时核对两份清单，缺少的跨模块目标由独立宿主替换。TheRouter 的生成资产按变体交给资源合并任务。
- [模拟绑定与资产](../lib_ebook_api/src/mock/) 由 `useMockNetwork` 装配。固定读接口的 JSON 必须与实际载荷类型一致，写接口按输入返回结果。独立登录与评论署名使用同一登录样本。账号 mock 的任一文本参数填 `fail` 可触发业务拒绝。

## 4. 原生构建（脚本书源沙箱）

`lib_book_source` 编译 [QuickJS](../third_party/quickjs/) 和 [JNI 桥](../lib_book_source/src/main/cpp/)。脚本引擎的 Release 仅支持 `arm64-v8a`，Debug 额外支持 `x86_64`。APK 中其他库可能支持更多架构。引擎未能加载时脚本执行返回不可用。

用 `./gradlew :lib_book_source:verifyDesktopJs` 构建桌面桥并确认 `DesktopJsHostTest` 全部通过。带 `--tests` 的筛选请单独运行。需 JDK 17 工具链，Windows 使用 Git Bash 和 MinGW-w64，Linux 使用 GCC。环境变量见[构建脚本](../scripts/build-desktop-js.sh)。普通 `test` 在没有桌面库时允许跳过这组用例。

真实书源样本只保存在 `lib_book_source/src/test/resources/`，不入库。仅使用获授权的数据。

- `scripted_real/` 供声明式书源离线测试使用。目录缺席时跳过，目录存在但文件不全时报告缺项。
- `scripted_corpus/` 回放已录制的搜索、详情、目录和正文，需桌面桥和含 `expect.json` 的样本。普通测试不联网录制，只有显式传入 `-Pcorpus.record` 或 `-Pcorpus.batch` 才启用对应的录制用例。

升级 Jsoup 时同时运行 `ElementBackendsTest` 和 `ScriptedCorpusReplayTest`，核对 HTML 实体、增补平面字符与正文内容。样本的计数规则见[回放测试](../lib_book_source/src/test/java/com/ebook/source/sandbox/ScriptedCorpusReplayTest.kt)。

## 5. 混淆

`module_app` 与独立功能 APK 的 Release 执行 R8 和资源压缩。TheRouter 规则由 `lib_book_common` 传递，JNI 规则归 `lib_book_source`。只补依赖内建规则未覆盖的反射入口，保留对应版本的 `mapping.txt`。见 [ADR-0071](adr/0071-release-rules.md)。

## 6. 测试

Compose 约定插件为 Debug、Release 启用带资源的单测组件，供预览打包资源。修改插件后用 `./gradlew generateDebugComposePreviewRunfiles generateReleaseComposePreviewRunfiles --dry-run` 检查任务依赖。两种变体共用 `src/test`，统计用例时按类名和方法名去重。

- JUnit 4 用例置于 `src/test/java`，类名 `<Subject>Test`，方法用反引号描述场景与结果。断言可观察的行为。异常用例同时确认失败步骤和未发生的副作用。
- ViewModel 测试用 `ViewModelRule` 管理主调度器，登记创建的实例，退出前等待协程结束。异步边界用可控应答，断言状态、事件和外部结果。
- 资源、真实 Room、生命周期和 Compose 交互交给 Robolectric。使用阅读配置前调用 `ReaderPreferences.init(applicationContext)`。
- 插桩测试位于 `src/androidTest/java`。人工连接设备后可用 `./gradlew connectedAndroidTest`。设备场景和缺口见[测试台账](test-coverage-todo.md)。

## 7. 文档与提交

按[文档规范](AGENTS.md)同步代码、注释与文档。架构决定遵循 [ADR 格式](adr/ADR-FORMAT.md)。提交钩子、版本判据和人工检查见[贡献指南](../CONTRIBUTING.md)。

涉及书源命名时，用 `git grep --untracked -nIi -e "[l]egado" -e "[g]edoor"` 检查工作区，包括尚未跟踪的文件。逐处按 [ADR-0072 决定 7](adr/0072-script-source-format-and-protocol-names.md#决定) 核对用途，同时检查新增文件名。不要按路径排除整个协议文件或测试目录。
