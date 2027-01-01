# 取源建条目收单主：ShelfEntryFetcher 与「新条目必带 book_info」守卫

Status: accepted

加书架和换源曾各自解析详情与目录，只有换源校验了书籍信息。解析器漏回信息时，新书刚入架就会被当成孤立条目清理。搜索、详情和换源现共用 `ShelfEntryFetcher`，在任何写入前检查解析结果。

## 边界

- 按所选书的 `tag` 取源。解析得到的条目必须匹配所选地址与来源，且带有书籍信息。详情页在解析前提供初始时间和页码，换源在校验通过后映射旧进度。
- 解析层只返回条目。将检查都留到落库时才做，会让详情页先展示错书、换源先计算无效进度。书架写入另由 `ShelfEntryStore` 在同一事务处理，提交后才发事件。
- 缺失书源、解析失败分别交给页面处理。取消继续向上传递，界面在收尾时解除加载状态。

锚点：`ShelfEntryFetcher.fetch`、`SearchShelf.add`、`BookDetailViewModel`、`BookRepository.switchSource`、`SearchViewModelTest`、`BookDetailViewModelSourceTest`、`BookRepositorySwitchSourceTest`。
