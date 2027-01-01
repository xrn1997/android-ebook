# BookRepository 按调用方切四个窄面

Status: accepted

书架、阅读器、导入和评论校准需要不同的能力。直接注入整个仓库会把所有方法都暴露给每个调用方，也扩大了测试替身的实现范围。四个接口共享同一个 `BookRepository` 单例，避免拆出多套事务和事件流。

## 决定

- `ShelfRepository` 管理条目、进度、导入判重、换源与提交后的书架事件。搜索和分类只需观察在架地址，直接订阅 Room 查询就能同时得到首份状态与后续增删。另存进程快照并依赖事件补丁，容易漏掉订阅前的更新。
- `ContentReader` 读取和刷新正文。`ChapterTocSync` 追更并在目录增长时返回可读条目。阅读器可按需组合这两个接口与书架接口。
- `CommentKeys` 负责读取、拆分和校准评论键。覆盖时转移关联必须和替换条目一起提交，不能作为独立操作暴露。
- 启动对账同时核对磁盘与数据库，只在应用入口取具体仓库。书源解析单独遵循 [ADR-0054](0054-shelf-entry-builder-single-owner.md)。

锚点：`ShelfFaces.kt`、`RepositoryModule`、`BookRepository`、`MyApplication.ContentStoreEntryPoint`、`SearchShelf`、`RepositoryReaderSessionGateway`、`LocalImportCoordinator`。
