# 系统只迁移外观与阅读设置

Status: accepted

系统备份可以分开处理数据库、缓存和偏好文件。只恢复书架会留下无法阅读的条目，连同账号一起恢复还可能把凭证带到另一台设备。

对旧版完整备份、云备份和设备迁移采用相同的允许列表。仅主题与阅读偏好可迁移。新增的数据文件默认留在本机，避免每加一种凭据都要补全多份排除清单。

用户在新设备重新配置服务器并登录。书籍原件、规则与进度由用户主动保存或通过[自建书库](../specs/library-sync-v1.md)交换。未上传的本地内容不会自动恢复。

锚点：[旧版备份规则](../../lib_book_common/src/main/res/xml/backup_rules.xml)、[云备份和设备迁移规则](../../lib_book_common/src/main/res/xml/data_extraction_rules.xml)。
