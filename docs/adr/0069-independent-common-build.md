# 联调用独立组合构建，发布按坐标验收

Status: accepted

`android-ebook` 发布时只认识 `io.github.xrn1997:common`。开发者显式启用 `localCommon` 时，Gradle 仅将这个坐标替换成 Foundation 的 `lib_common`。两边独立检出、构建与发版。

## 理由

两个仓库的约定插件可以同名，但应用方式和版本各自演进。让 ebook 的构建逻辑解释 Foundation 的模块，可能改变库的插件、变体、测试依赖，甚至把宿主的独立调试模式传给库。组合构建读取 Foundation 自己的版本目录和约定插件，把联调输出放在 ebook 侧。

根据邻目录自动切换会使开发机和 CI 构建不同的代码。手工复制 AAR 或覆盖 Maven Local 还可能把过期二进制当成源码。`common` 只从 Maven Central 解析，避免其他仓库的鉴权失败中断解析。只有开发命令可以显式替换。正式验收检查关闭替换开关、集成态以及实际解析到的模块坐标。

锚点：`settings.gradle.kts`、`lib-common-build/settings.gradle.kts`、`AndroidComponentConventionPlugin`、`:module_app:verifyRelease`。
