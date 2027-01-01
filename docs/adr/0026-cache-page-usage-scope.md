# 缓存管理页：cacheDir 三档可清、书籍内容不计入不删只单列呈现

Status: accepted

用户想知道阅读器的磁盘占用，也需要确认清理缓存不会删书。离线正文可能占大部分空间，混入可清理总量会高估可释放的容量。缓存页分别呈现两类数据。

- `CacheModel.cacheBreakdown` 按图片、临时文件、其他目录统计 `cacheDir`。每项只计一次，三项之和驱动清理按钮与确认信息。清理不完整时要提示用户并重新测量。
- `BookStore.storageUsage` 一次遍历统计正文目录的占用和册数。未完成的导入占空间，但不计入册数。页面只展示统计值。
- 删书需要同时处理书架记录和文件，入口保留在书架。有主页路由时可从书籍行返回书架，独立运行缺少路由时只显示说明。

锚点：`CacheModel`、`BookStore.storageUsage`、`CacheManageViewModelTest`、`CacheManageActivity`。
