# 下载中心统一判断正在下载的章节

Status: accepted

书籍列表与选章页需要显示同一项下载进度。仅按章节地址匹配会把其他书的同址章节、甚至撤销后重新排队的章节标成正在下载。两个页面共享 `DownloadCenterSession` 的判断。

- 只有 `Progress` 提供当前任务。会话按任务编号、书目地址、来源与章节地址核对队列快照。暂停与完成清空当前任务，页面也要排除按书暂停的记录。
- `DownloadManageViewModel` 接收服务状态，刷新分组与当前打开的选章页。将刷新留在宿主，避免界面重组重复启动查询。
- 确认下载后立即合入排队序号、收起暂停标志，实际状态再按数据库刷新。选章计划、队列写入和服务生命周期分别见 ADR-0048、ADR-0036 与 ADR-0049。

锚点：`DownloadCenterSession`、`DownloadManageViewModel`、`ChapterDownloadStatus`、`DownloadCenterSessionTest`。
