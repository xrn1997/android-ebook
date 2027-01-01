# 版本更新检查：策略归 module_me、网络归 lib_ebook_api、角标结论不落地

Status: accepted

提交 `f54d8a9` 首次接入真实版本更新检查，review 发现策略归属、客户端命名、角标持久化三处结构性缺陷。决定将策略从 `lib_ebook_api` 移至 `module_me`，建专属 `@Named("release")` 客户端，角标结论改为每次现场派生——因为"是否有新版"是派生态，落地成布尔量无人通知装机版本变更。

## 背景

- 提交 `f54d8a9` 把 `ReleaseRepository`（含双源顺序、failover、`.apk` 过滤）整体落在 `lib_ebook_api`，复用 `@Named("source")` 书源客户端，并把"是否有新版"作为布尔结论持久化。
- review 发现三条直接改变用户所见的缺陷：① 角标存的布尔量用户升级安装后仍挂最长 7 天；② 远端 tag 解析不出版本时被当成"已是最新"，既覆盖旧结论又刷新限频时间戳（假结论占住 7 天窗口）；③ 弹窗标题把 tag `V1.2.0` 插进自带 `v` 前缀的文案，渲染成「发现新版本 vV1.2.0」。
- 另有两条结构性问题：`lib_ebook_api` 只承担「Retrofit 服务 / 数据实体 / 拦截器」，出现第一个 Repository 破坏了分层描述；书源客户端专属绑定「第三方书源抓取」，拿去打公开 JSON API 属命名失真（还带面向中文 URL 的 `EncodingInterceptor`）。

## 决策

1. `lib_ebook_api` 负责平台数据契约和网络请求。`module_me` 的 `ReleaseRepository` 先查 GitHub，再查 GitCode，取首个标签可解析的发布。按顺序选择文件名以 `.apk` 结尾、链接为 HTTPS 且不带用户凭据的附件。缺包时仍展示发布说明。
2. `@Named("release")` 客户端只用 HTTPS，禁止降级重定向。公开平台请求无需账号 token、书源编码拦截器或处理业务信封的 `CoroutineAdapter`。
3. `ReleaseStateStore` 只保存上次成功检查的时间和版本标签。角标随当前安装版本重新计算，应用升级后自动消失。
4. `ReleaseStateStore.recordConclusion()` 无法比较版本时保留原标签和成功时间。静默检查不弹窗，手动检查显示检查失败。关闭检查窗口即放弃本次结果。
5. `AppVersion` 按数字段逐个比较，缺段补零，保留历史标签的尾缀。缺少数字、数值越界或尾缀夹在数字段之间时，解析失败。
6. **DTO 字段一律可空**，不在全局 `Json` 上开 `coerceInputValues`：两平台契约允许 `name`/`body`/`assets` 为 `null`，全局开关会把契约违规静默降级成默认值并波及 ebook-server 全部 DTO。
7. 真实绑定在 `module_app/src/real`。模拟绑定与平台原始 JSON 样例在 `lib_ebook_api/src/mock`，供 mock、独立调试和阅读模块设备测试共用。
8. 发布位置固定为 `xrn1997/android-ebook`，避免用户配置指向其他项目。

## 权衡

- **策略不放 `lib_ebook_api`**：本仓其余 Repository 无一例外在 `lib_book_common` 或功能模块里；且「先打哪个源、什么算有效结果、无 APK 的发布要不要返回」是本 App 的应用策略，不是网络契约。选 `module_me` 而非 `lib_book_common`：当前消费者只有设置页，按「共享件须被 ≥2 个功能模块共用才进共享层，单模块件归唯一使用方」的判据它还不该上浮。
- **角标不存结论布尔量**：存结论省一次比较，代价是「装机版本已变」这件事没有任何写入点会通知它——派生形态让升级安装后自动纠正。
- 公网版本检查无须局域网权限。自建服务器和书源的网络权限见 [ADR-0022](0022-manifest-permission-minimization.md)。
- **无 `.apk` 附件不算源失败**：「有新版可升」与「能否一键下载安装包」是两件事。降级形态由 UI 承担（收起下载按钮、提示去发布页），而不是回退到备用源——备用源在这种发布上给不出更好的答案，还会白耗一次往返。
- **尾缀序不实现语义化版本的预发布序**：`latest` 端点本身已排除 prerelease，能作为 latest 出现的带尾缀 tag 就是「同版本号的后一轮发布」（如 `V1.1.7alpha` 补发）。真要支持预发布序需在发布流程里约定 tag 模板，比较层不猜语义。
- **mock 忽略 `endpoint` 入参**：一份资产表达不了两个源，failover 不在 mock 里验，由 `ReleaseRepositoryTest` 用假数据源锁住（含「协程取消不算源失败」「无 `.apk` 不算源失败」两条）。

静默检查尚未结束时，手动检查复用在途请求并展示结果，见 `ReleaseCheckController.check`。

锚点：`ReleaseRepository`；`EncodingInterceptor`；`ReleaseService`
