# 安卓小说阅读器

<p>
  <img src="https://img.shields.io/badge/Platform-Android-brightgreen?style=flat-square" alt="Platform Android" />
  <img src="https://img.shields.io/badge/Language-Kotlin-blue?style=flat-square" alt="Language Kotlin" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-orange?style=flat-square" alt="License Apache-2.0" />
  <img src="https://img.shields.io/github/stars/xrn1997/android-ebook?style=social" alt="GitHub stars" />
</p>

一个 100% Kotlin 开发的安卓小说阅读器，MVI + 多模块架构，界面已全部迁移到 Jetpack Compose（含阅读器）。
最初是我本科毕业设计（2020 届），此后更新就没彻底停下——纯粹兴趣使然，维护节奏比较随缘，但一定会慢慢改、慢慢优化。

功能持续优化中，欢迎 Star、交流与提建议。

## 功能特性

- **账号体系**：邮箱为登录主标识，三步注册（发码 → 建号 → 登录）、双 token 会话静默续期、密码不落盘；忘记密码走邮箱验证码，已登录可凭旧密码直接改密

- **书架与阅读**：本地 txt 导入与书源在线下载，章节缓存离线阅读，阅读界面设置（背景主题/字号等），阅读中可跨书源换书（进度按章序号带过去），下载为前台服务（兼容 Android 14+）

- **书城与搜索**：书源由 **JSON 规则**驱动，适配新网站优先改 JSON 规则；**多书源共存**——书源全部由用户自行导入（应用不随包携带任何书源，见 ADR-0033），「我的 → 设置 → 书源管理」可启用/禁用/删除并设默认源，每本书绑定自己的源各自解析；支持原生规则与脚本书源两种出身，脚本在零权限沙箱进程中执行；搜索为跨源聚合（结果标注所属源，单源失败不影响其余），书城顶部可切换浏览源；搜索历史支持快捷点选与一键清除（粒子爆炸动效）。**注意**：应用只保证书源解析引擎（规则词法/求值/取文 + JS 沙箱执行器）的正确性，不保证用户导入的具体书源能正常加载——书源规则由第三方社区维护，站点改版或规则编写错误可能导致解析失败

- **自建书库**可在「我的 → 设置 → 书库同步」上传和取回书源、TXT / EPUB / PDF 原件及网络书目。TXT、EPUB 可导入本机书架，PDF 支持上传和另存。未配置服务器也能独立阅读。
- **书库讨论与公开评论**分开显示。书主可以在书库中按 UID 分享一本书，读者可以参与该书讨论并删除自己的发言。书主可以删除书内任意评论。阅读器中的章节评论仍公开，个人中心可长按删除自己的公开评论。

- **个人中心**：阅读概览、缓存管理、昵称/头像修改（拍照/相册 + 圆形裁剪）、设置与关于（用户协议/隐私政策/开源许可）

> 搜索书籍？书源说的算！书籍分类？书源说的算！

## 应用截图

<div style="display: flex; justify-content: center;">
  <figure style="text-align: center; margin-right: 20px;">
    <img src="./image/book.jpg" alt="书架" style="width: 160px; padding: 5px;">
  </figure>
  <figure style="text-align: center; margin-right: 20px;">
    <img src="./image/find.jpg" alt="书城" style="width: 160px; padding: 5px;">
  </figure>
  <figure style="text-align: center; margin-right: 20px;">
    <img src="./image/me.jpg" alt="我的" style="width: 160px; padding: 5px;">
  </figure>
  <figure style="text-align: center; margin-right: 20px;">
    <img src="./image/read.jpg" alt="阅读" style="width: 160px; padding: 5px;">
  </figure>
  <figure style="text-align: center;">
    <img src="./image/login.jpg" alt="登录" style="width: 160px; padding: 5px;">
  </figure>
</div>

## 使用自建书库

1. 部署支持[书库协议](docs/specs/library-sync-v1.md)的 [ebook-server](https://github.com/xrn1997/ebook-server)。在「我的 → 设置 → 服务器地址」填写地址，重启并登录。
2. 在「书库同步 → 书源同步」按需上传单条规则或批量上传缺少的书源。新设备取回时先预览，再确认导入。脚本只从可信来源导入。规则可能包含私人请求头，请先检查。
3. 从系统文件选择器上传原件，单件最大 128 MiB。本机章节缓存无法还原原始文件。超出[本机解析上限](docs/specs/local-book-import-design.md)的 EPUB 仍可备份和另存，元数据超限时书名取自文件名。网络书先同步对应书源，再上传链接。受邀者须自行配置兼容的书源。
4. 在书籍下点「同步进度」。旧设备先退出阅读器，核对本机与服务器后上传。新设备取回同一版本并加入书架，点「按服务器进度阅读」。旧版导入的文件可用「校验旧书原件」逐章核对，原件需与本机完全一致。补过章节的条目不再与旧原件同步，恢复原件也不会覆盖这份条目。
5. 在「讨论与管理 → 管理授权」查看名单，输入同一服务器上对方的 UID 授权，也可撤销。UID 可在「我的」查看。每人只读写自己的进度。删除服务器书籍会清除该书所有讨论、授权和进度，已经下载的副本无法收回。
6. 在「书源同步」中可查看历史，恢复为服务器新版本。删除服务器书源会清除全部历史，仍有关联网络书时会被拦截。
7. 在「OPDS 与备份」创建第三方阅读器专用凭据，或导出包含书源历史和自有原件的 ZIP。请妥善保管未加密备份，注销账号前先确认备份可读。

同步由用户主动发起。阅读器只在本机保存进度，不会自动上传。真实版连接自建实例，模拟版使用本地模拟数据。

## 快速开始

### 环境要求

| 项              | 要求                                              |
| -------------- | ----------------------------------------------- |
| Android Studio | >= 2026.2.2（Rabbit 2，低版本不支持当前 AGP，见[官方兼容表](https://developer.android.com/studio/releases#android_gradle_plugin_and_android_studio_compatibility)） |
| JDK            | 17（Android Studio 自带 JBR 即可）                    |
| Gradle / AGP   | 9.6.0 / 9.5.2（wrapper 自带，无需本地安装）                |
| 目标设备           | compileSdk/targetSdk 37、minSdk 26（Android 8.0+） |

### 构建运行

项目提供 **real / mock 双构建**，无需后端服务器也能完整开发调试：

```bash
# 克隆项目
git clone git@github.com:xrn1997/android-ebook.git

# mock 构建：内存数据源，开箱即用（推荐先跑这个）
./gradlew :module_app:assembleMockDebug

# real 构建：连接真实后端，需先本地启动
# ebook-server（Go）：https://github.com/xrn1997/ebook-server
./gradlew :module_app:assembleRealDebug
```

> **Windows PowerShell** 下用 `.\gradlew` 替代 `./gradlew`。

补充说明：

- **后端基址**：应用**不内置服务器地址**（ADR-0053）——在 App 内「设置 → 服务器地址」填入你自己的 ebook-server 地址，重启后生效、改址会退出登录；未配置时阅读与书源照常，登录、评论、书库同步和 OPDS 管理不可用。局域网真机调试的限制见 [docs/architecture.md](docs/architecture.md) 认证与会话一节。

- **lib_common 联调** 默认使用 Maven Central 的 `io.github.xrn1997:common`。本地源码联调加 `-PlocalCommon=true`，目录布局见[开发指南](docs/development.md#lib_common-的本地联调)。

- **独立模块开发**：`gradle.properties` 中 `isModule=true` 时，各功能模块可作为独立 App 运行（自带 mock 数据源，免后端），便于单模块开发调试

## 项目结构

依赖方向：**业务模块 → lib\_book\_common → lib\_book\_source → lib\_ebook\_api / lib\_ebook\_db**（lib\_book\_common 与 lib\_book\_source 都对 lib\_ebook\_api、lib\_ebook\_db 并列 `api` 依赖；功能模块互不依赖，跨模块走 TheRouter + Provider 接口）。

```
module_app        → 应用入口，组装所有功能模块（real/mock 双 flavor）
module_main       → 主页、启动页
module_book       → 书籍阅读、管理、评论、本地书导入（含阅读器与下载，全部 Compose）
module_find       → 书城、搜索、书库浏览、书源管理
module_me         → 个人中心、头像、评论管理、版本更新检查
module_login      → 登录/注册/密码
lib_book_common   → ebook 域共享 UI 组件、Provider 接口、书源管理器（通用工具类/基类归 lib_common）
lib_book_source   → 书源解析专用层：原生解析器、脚本书源解释器（规则词法/求值/取文）、`:js` 沙箱执行器（vendored QuickJS + JNI 桥）
lib_ebook_api     → 网络层：Retrofit 服务、数据实体、OkHttp 拦截器
lib_ebook_db      → Room 数据库实体与 DAO
lib-common-build/ → lib_common 迷你独立构建（本地源码联调时启用）
build-logic/      → 自定义 Gradle 约定插件（统一构建配置）
docs/adr/         → 架构决策记录（ADR）
```

## 技术栈

> 完整版本以 [`gradle/libs.versions.toml`](gradle/libs.versions.toml) 为准。

- **语言与构建**：Kotlin 2.4.10、Gradle 9.6.0 + AGP 9.5.2（内置 Kotlin）、KSP、版本目录

- **UI**：Jetpack Compose（全部页面，含阅读器），Material Design 3

- **架构**：MVI（State / Intent / Effect，单向数据流），Hilt 依赖注入，Coroutines + Flow（RxJava 已全部移除）

- **网络与数据**：Retrofit + OkHttp、Room、Jsoup（原生书源解析）、Coil（图片）

- **书源引擎**：原生规则解析器（Jsoup）+ 脚本书源解释器（规则词法/求值/取文）+ `:js` 沙箱执行器（vendored QuickJS C 引擎 + JNI 桥，零权限隔离进程）

- **跨模块**：TheRouter 路由 + Provider 接口

## 近期重大更新

**界面全面 Compose 化**

- 全部页面已完成迁移（含阅读器：翻页状态机、章节目录、亮度/字体/设置面板均为 Compose），ViewBinding 与 XML 布局已移除（迁移终态见 ADR-0001）

- 认证域四页（登录/注册/验证身份/改密）统一为标准 M3 表单风格，发码按钮带 60 秒倒计时（与服务端频控对齐）

- 书城/搜索页按共享设计语言重设计：胶囊分类标签、圆形揭示、空输入抖动、清除历史的粒子爆炸等动效用 Compose 重制保留（见 ADR-0006）

- 跨模块共享组件收敛到 `lib_book_common`（卡片/列表项/标签/封面统一设计语言，见 ADR-0006）

**认证体系现代化**

- 账号模型对齐：邮箱为登录主标识（用户名仅展示用），三步注册、改密双路径（已登录旧密码 / 忘记密码邮箱验证码）（见 ADR-0009）

- 双 token（access 2h + refresh 30d）会话：密码不落盘、access 只驻内存、启动恢复经 refresh token 静默续期、A0230 过期单飞静默刷新、会话过期统一收口（见 ADR-0008/0010/0011）

- API 契约对齐：HTTP 恒 200 + `RespDTO` 信封 + 五位业务码，传输/业务/客户端异常三层分治（见 ADR-0007）

**后端与离线开发**

- [ebook-server](https://github.com/xrn1997/ebook-server)（Go）重写替代 2022 年过期的旧服务器，提供注册/登录/刷新/改密/忘记密码/评论等能力；应用不内置服务器地址（ADR-0053），基址由用户在 App 内自行配置（重启生效），代码不硬编码

- mock 数据源机制：`real`/`mock` 双 flavor + 独立模块自动切换，无后端也能完整开发调试

- 我的页新增阅读概览、缓存管理、设置/关于体系（用户协议/隐私政策/开源许可）

- 搜索历史语义收敛：全量展示 + 点选快捷搜索 + 一键清除，不做子串过滤（见 ADR-0005）

**架构与工程化**

- Java → Kotlin 100% 迁移；Dagger → Hilt（全项目 `@HiltViewModel` + `@Inject`）

- 删除 MVP 统一 MVVM，移除 DataBinding 与 ViewBinding，界面全部迁移至 Compose

- TheRouter 替换 ARouter（停止维护）（希望开源库作者人没事 🙏）

- RxJava3 → Coroutines 迁移完成：全项目移除 Rx 依赖与引用，异步统一 suspend + Flow

- 增加 build-logic 约定插件（支持 KTS 模块 lib/app 互转）；common 模块（lib\_common）已上传 Maven 中央仓库（迭代期经迷你独立构建联动，如需源码请联系我）

- KSP 全面替代 KAPT；Gradle 升级至 **9.6.0**，Kotlin 升级至 **2.4.10**，AGP **9.5.2**（内置 Kotlin），目标设备 API 37

**UI 与功能**

- 重构头像裁剪功能（[CircleImageView](https://github.com/hdodenhof/CircleImageView)，停止维护），图片选择从真实路径改为全程使用 URI；移除 [AndroidUtilCode](https://github.com/Blankj/AndroidUtilCode)（停止维护）

- 支持沉浸式状态栏；适配深色模式（阅读界面豁免，使用用户自选的阅读背景主题）

- 下载服务改为前台服务，兼容 Android 14+

**数据与存储**

- [greenDAO](https://github.com/greenrobot/greenDAO) → [ObjectBox](https://objectbox.io/) → [Room](https://developer.android.com/jetpack/androidx/releases/room) 两步迁移完成，自然键 + 自增键并存的 ID 策略，规避 ObjectBox 的 ID 复用问题（见 ADR-0003）

- 事件总线从 RxBus 迁移到 SharedFlow（见 ADR-0004）

## 项目方向

- 持续修复 bug

- 补充本地书籍格式支持

- 书架批量检查章节更新与更新红点

- 持续完善后端（ebook-server）能力

- 加一些有趣功能（看心情 😎）

## 参与贡献

欢迎 Issue 与 PR：

- Agent 常驻规则见 [AGENTS.md](AGENTS.md)；当前架构见 [docs/architecture.md](docs/architecture.md)；构建、测试与工具链见 [docs/development.md](docs/development.md)

- 提交规范、钩子安装与发版流程见 [CONTRIBUTING.md](CONTRIBUTING.md)

- 文档该放哪见 [docs/AGENTS.md](docs/AGENTS.md)

- 书源规则说明（格式、导入、创建）见 [docs/book-source-rules.md](docs/book-source-rules.md)

- 重大架构决策以 [docs/adr/](docs/adr/) 的 ADR 为准，术语定义见 [CONTEXT.md](CONTEXT.md)

- 提交遵循 [Conventional Commits](https://www.conventionalcommits.org/)（中文描述，详见 [CONTRIBUTING.md](CONTRIBUTING.md)）

- 无后端环境时使用 mock 构建（见 [快速开始](#构建运行)），涉及新接口请同步 mock 实现与 JSON 资产

## 免责声明与许可证

本项目仅用于**学习与个人技术交流**，**不用于任何商业用途，无任何盈利目的**。

基于 [Apache License 2.0](LICENSE) 开源。

## 联系方式

遇到问题请提 Issue，不限格式，但需要能描述清楚问题。无效或乱提交的 Issue 会被直接关闭。
