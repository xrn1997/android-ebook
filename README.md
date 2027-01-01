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

- **书架与阅读**：本地 TXT / EPUB 导入与书源在线下载，章节缓存离线阅读，阅读界面设置（背景主题/字号等），阅读中可跨书源换书（进度按章序号带过去），下载为前台服务（兼容 Android 14+）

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
| JDK            | [Gradle 守护进程使用 JDK 25](gradle/gradle-daemon-jvm.properties)，Android 字节码目标为 17 |
| Gradle / AGP   | 9.9.4 / 9.5.2（wrapper 自带，无需本地安装）                |
| 目标设备           | compileSdk/targetSdk 37、minSdk 26（Android 8.0+） |

### 构建运行

`mock` 可离线调试账号和书库，`real` 使用你配置的后端。默认从 Maven Central 解析 `io.github.xrn1997:common`。依赖尚未发布时，按[开发指南](docs/development.md#lib_common-的本地联调)放置 Foundation 源码，并在开发命令中加 `-PlocalCommon=true`。

```bash
# 克隆项目
git clone git@github.com:xrn1997/android-ebook.git
cd android-ebook
chmod +x gradlew  # Linux / macOS 首次使用

# 离线样本
./gradlew :module_app:assembleMockDebug

# real 构建，登录和同步前需配置 ebook-server
./gradlew :module_app:assembleRealDebug
```

> **Windows PowerShell** 下用 `.\gradlew` 替代 `./gradlew`。

在「我的 → 设置 → 服务器地址」填写自己的 ebook-server 地址，重启后生效。省略协议默认 HTTPS。远程 HTTP 会明文传输凭据，需要额外确认。换址会退出登录。未配置时仍能阅读与导入书源。

系统备份与换机仅保留主题和阅读设置。换机前请自行保存书籍原件并按需[导出书库](#使用自建书库)，新设备需重新配置服务器并登录。

运行单个功能模块见[独立调试](docs/development.md#3-模块独立运行与-mock)。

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

- **语言与构建**：Kotlin 2.4.21、AGP 内置 Kotlin、KSP、版本目录

- **UI**：Jetpack Compose（全部页面，含阅读器），Material Design 3

- **架构**：MVI（State / Intent / Effect，单向数据流），Hilt 依赖注入，Coroutines + Flow（RxJava 已全部移除）

- **网络与数据**：Retrofit + OkHttp、Room、Jsoup（原生书源解析）、Coil（图片）

- **书源引擎**：原生规则解析器（Jsoup）+ 脚本书源解释器（规则词法/求值/取文）+ `:js` 沙箱执行器（vendored QuickJS C 引擎 + JNI 桥，零权限隔离进程）

- **跨模块**：TheRouter 路由 + Provider 接口

发布历史与升级注意事项见[更新日志](CHANGELOG.md)。

## 项目方向

- 持续修复 bug

- 补充本地书籍格式支持

- 书架批量检查章节更新与更新红点

- 持续完善后端（ebook-server）能力

- 加一些有趣功能（看心情 😎）

## 参与贡献

欢迎 Issue 与 PR。

- Agent 常驻规则见 [AGENTS.md](AGENTS.md)；当前架构见 [docs/architecture.md](docs/architecture.md)；构建、测试与工具链见 [docs/development.md](docs/development.md)

- 提交规范、钩子安装与发版流程见 [CONTRIBUTING.md](CONTRIBUTING.md)

- 文档该放哪见 [docs/AGENTS.md](docs/AGENTS.md)

- 书源规则说明（格式、导入、创建）见 [docs/book-source-rules.md](docs/book-source-rules.md)

- 重大架构决策以 [docs/adr/](docs/adr/) 的 ADR 为准，术语定义见 [CONTEXT.md](CONTEXT.md)

- 无后端环境时使用 mock 构建（见 [快速开始](#构建运行)），涉及新接口请同步 mock 实现与 JSON 资产

## 免责声明与许可证

本项目仅用于**学习与个人技术交流**，**不用于任何商业用途，无任何盈利目的**。

基于 [Apache License 2.0](LICENSE) 开源。

## 联系方式

遇到问题请提 Issue，不限格式，但需要能描述清楚问题。无效或乱提交的 Issue 会被直接关闭。
