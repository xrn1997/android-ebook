# 按书籍类型提供单章刷新，保留旧正文直到新章可读

Status: accepted

网络书的章名与地址可能不变，正文却已修订。刷新前先删除缓存，一次断网就会让原本可离线阅读的章节消失。因此单章刷新和批量强刷共用取文与发布逻辑，仅调度方式不同。

- 菜单按书籍类型决定。网络书有下载、刷新、换源与评论，本地书只保留评论。入口路径不改变书的能力。
- 单章刷新绑定当前书及章节的实际存储序号。取回非空正文后先写同目录临时文件，在确认请求仍有效时替换。失败保留旧正文和当前位置。刷新期间已切章时，只让原章的页面和块数失效，不跳回。失效前的迟到结果不能覆盖新版本。
- 批量强刷仍使用前台下载队列。耗尽重试后将有旧正文的章节与无内容的失败章分别报告，用户可以判断离线时是否仍能继续阅读。

取代 [ADR-0032](0032-reader-top-bar-menu-by-book-type-and-single-chapter-refresh.md)。

锚点：`ReaderSession.refreshCurrentChapter`、`BookStore.loadNetworkChapter`、`ChapterContentCache`、`DownloadRunnerTest`。
