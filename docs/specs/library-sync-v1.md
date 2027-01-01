# 自建书库同步协议 v1

> **状态：生效（2026-12-19）。**

本契约用于 Android 和其他独立客户端接入 ebook-server。所有操作由用户发起。断开服务器不撤销本机书架、缓存或已导入的书源。

## 范围与身份

业务路径以 `/api/v1/library` 为前缀。沿用实例的 Bearer access token、刷新接口和 JSON 信封。成功为 HTTP 200、`code="00000"`，结果位于 `data`。错误沿用 `A0230`（会话失效）、`A0400`（参数或格式错误）、`A0404`（不存在或无权访问），`A0409` 表示基线落后，`A0412` 表示书源仍被网络书引用。收到冲突后重新展示两端内容，由用户决定是否继续。

所有 ID 在实例内有效，切换服务器或账号必须清空待确认的操作、清单、预览和密码。每个账号可以上传自己的书，也可以是另一账号指定的读者。仅书主可以授权。账号密码、令牌、Cookie 存储和本机文件路径均不属于协议字段。用户规则及链接本身可能携带敏感内容。

`GET /sources`、`GET /books`、`GET /books/{id}/grants`、`GET /books/{id}/comments` 从 `after=0` 起步，返回 `{"items":[],"next_after":0}` 结构，按正 ID 严格递增（授权按 `user_id`）。非零游标必须等于本页最后一条记录的 ID，下一页从该游标继续。每一轮都从头枚举，以便发现原有 ID 的新修订和新授权的早期书籍。页内 ID 可有空洞，不能自行加一。清单中缺失的资源不触发本地删除。

## 书源

| 操作 | 契约 |
|---|---|
| GET /sources | 摘要含 `id`、`tag`、`name`、`dialect`、`revision`、`sha256` |
| GET /sources/{id} | 摘要加 `rule_json` 字符串。可指定 `revision` 获取历史原文 |
| DELETE /sources/{id}?base_revision=N | N 为当前正修订号。删除服务器上的全部版本，仍有关联网络书时拒绝删除 |
| POST /sources | 提交 `tag`、`name`、`dialect`、`rule_json`、`base_source_id` 和 `base_revision`，返回当前详情 |

规则原文是单个 JSON 对象的字符串，最多 1 MiB。SHA-256 针对该字符串的 UTF-8 字节，使用小写十六进制。外层传输转义不参与摘要。`dialect` 是区分大小写的传输值。`dialect` 为 `android` 时，原生规则的 `url` 必须等于 `tag`。`dialect` 为 `legado` 时，脚本规则的 `bookSourceUrl` 必须等于 `tag`。脚本扩展字段、顺序和空白应原样保留。客户端负责验证与解释，服务端不代表某个引擎承诺执行兼容性。

新来源传 `base_revision=0`，`base_source_id` 省略或为 0。更新与历史恢复同时提交用户确认过的正数书源 ID 和正修订号。只提供其中一项返回 `A0400`。删除再重建后即使地址和修订号相同，旧 ID 的提交也返回 `A0409`。当前原文、名称和方言都相同时重复提交返回当前修订。

批量补传只发送远端缺失的来源，保持基线 0，遇到并发新增时不覆盖。预览按地址记录名称、方言和待发原文的摘要，逐项发送前重新核对。单项预览失败不影响其他项，该项本轮不发送。预览后删除或变更的项跳过，重新确认后才能发送新内容。取消或会话过期会中止整批。

恢复前核验摘要、来源、方言与同址预览。提交时再次核对预览对应的本机行，期间新增、删除、改规则或启停过的来源保留本机现状，提示重新预览。书源授权和站点会话不随书籍分享。

历史恢复使用旧版本的完整内容配合**当前**基线重新提交。内容不同会形成新修订，历史行和本机规则均不变。删除书源和书籍成功返回 `{"deleted":true}`，仅影响服务器。

## 书籍

| 操作 | 契约 |
|---|---|
| POST /files | multipart 表单 `file`、`title`、`author`、`format`。原件最大 128 MiB，格式取 `txt`、`epub`、`pdf` |
| POST /links | JSON 传 `title`、`author`、`source_tag`、`url`。先保存书主自己的来源，再提交绝对 HTTP(S) 链接 |
| GET /books | 列出拥有和获授权的书籍。每项含 `id`、`title`、`author`、`format`、`owned`、`size`、`sha256`、`source_tag`、`url` |
| GET /books/{id} | 单条详情，权限和字段与清单一致 |
| DELETE /books/{id} | 书主永久移除该条目及其原件、授权、全部讨论和所有读者在该书上的位置，关联来源保留 |
| GET /books/{id}/file | 成功返回原件，支持 HTTP Range。整件下载须校验字节数和 SHA-256，写入失败清理暂存内容 |

文件按账号与原件摘要判重，显示名称相同的不同内容各自成书。网络版以账号、来源和 URL 判重，`format=network`，摘要为空、长度为 0。文件版的来源和链接为空。重复上传返回既有书籍，保留此前授权和讨论。不同版本之间不猜测页码对应关系。

## 分享与讨论

书主用 `GET /books/{id}/grants` 取授权名单，每项含 `user_id` 和 `username`，按 `user_id` 升序分页。仅书主可见。用 `PUT /books/{id}/grants/{uid}` 提交 `{"enabled":true}` 授权，传 false 撤销。读者可以获取该书、在其下发言及删除本人发言，服务端也允许书主清理该书讨论。服务器每次请求核验权限。撤权后无法继续取书或参与讨论，已下载副本不受影响。

`POST /books/{id}/comments` 接收 `content`（非空白，最多 1,000 个 Unicode 码点）。GET 同路径分页取回讨论。返回记录含 `id`、`user_id`、`username`、`content`、`created_at`（RFC 3339）。`DELETE /books/{id}/comments/{comment}` 删除。公开章节评论仅按[公开评论契约](comment-api-contract.md)访问，两者不能互相作为授权依据。

## 私有阅读位置

`GET /books/{id}/position` 只读当前账号的记录。书主不能查询读者的进度。有权限但尚未保存时，`data` 为 `{"book_id":9,"revision":0,"locator":null,"updated_at":null}`，不会创建占位行。书籍不存在或已撤权返回 `A0404`。已有位置时 `revision` 为正数，`locator` 为对象，`updated_at` 为 RFC 3339 时间。

`PUT /books/{id}/position` 提交 `base_revision` 和不超过 16 KiB 的非空 `locator` 对象，返回格式与 GET 一致。首次传 0，更新必须带确认过的服务器修订。冲突 `A0409` 时刷新后重新选择，不按设备时间或“读得更远”覆盖。服务端不解释位置内部的方言。

### 可重排正文 chapter v1

Android 的 TXT、EPUB 和网络书使用以下约定。客户端可以独立实现，也可以保留自己的方言。以本机目录第二项为例，持久化章号为 4，正文展示串为两个全角空格加 `📘abc`。偏移 4 恰好指向 `a`，上下文是 `abc`。

```json
{"base_revision":0,"locator":{"kind":"chapter","version":1,"chapter_index":1,"chapter_name":"第二章","chapter_ordinal":4,"offset_utf16":4,"context_sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}}
```

| 字段 | 含义 |
|---|---|
| `kind`、`version` | 固定为字符串 `chapter` 和整数 1 |
| `chapter_index` | 从 0 起的原目录列表位置，供人核对。不能直接拿它跳转 |
| `chapter_name` | 精确章名，非空白、不含控制字符，最长 512 个 UTF-16 代码单元 |
| `chapter_ordinal` | 文件版使用的非负章号，允许稀疏。文件身份由格式和原件 SHA-256 确认 |
| `chapter_ref_sha256` | 网络版使用的章节定位链接原文摘要。对 UTF-8 字节计算 SHA-256，小写十六进制。网络书先核对来源标识和书籍 URL |
| `offset_utf16`、`context_sha256` | 可选且成对出现。前者是屏首或滚屏锚定块首行在整章展示串中的 UTF-16 偏移。取从该点向后最多 64 个 UTF-16 代码单元，末尾不截断代理对，对 UTF-8 字节计算小写十六进制 SHA-256 |

文件章号与网络摘要二选一。展示串只含正文，各段去开头 BOM、首尾空白，连续空白压成一个半角空格，丢弃空段。每段前加两个 U+3000，段间用单个 LF 分隔。未记录正文位置时省略偏移和上下文，两端只对齐到章首。链接原文、本机路径、正文和本机屏号均不作为定位字段。

客户端先按章名和章号或链接摘要查找。若目录修改，只允许用户确认唯一同名章的章首。重名且无法核定、缺章或方言不明时停止自动定位。排版时校验上下文，取包含该偏移的本机屏，校验失败由读者决定是否从章首重新开始。Android 遇到无法识别的字段或方言时也禁止覆盖原记录。PDF 可作为原件交换，暂无内置阅读和进度适配。

## OPDS 与导出

- `POST /opds-keys` 接收 `name`，返回 `id`、`name`、`created_at` 和只返回一次的 `secret`。GET 同路径返回凭据数组，`DELETE /opds-keys/{id}` 撤销。独立目录 `/opds/v2` 通过 Basic 用户名 `opds` 和专用密码访问，使用 [OPDS 2.0](https://specs.opds.io/opds-2.0.html) 与标准 HTTP 状态。只列有权访问的原件，不提供写操作。
- `GET /export` 成功返回 ZIP，根目录 `manifest.json` 含 `version=1`、`sources`（全部历史原文）、`books`（自有书目）、`positions` 和 `comments`（本人发言），文件为 `books/{sha256}.{format}`。不含收到的共享原件或 OPDS 密钥。位置以字符串保存原始定位 JSON。共享书上的本人进度和发言也会导出，即使 `books` 不含该书。导出文件未加密。
- 客户端核对版本、四类记录和书源原文。每个书源 ID 对应唯一 `tag`，修订从 1 起连续，记录可乱序。书目按[书籍](#书籍)的身份规则判重。原件路径、长度、CRC 与 SHA-256 均须匹配。缺件、重复和损坏均拒绝交付。
- 原件和 ZIP 请求在开始传输前失败时仍返回 JSON 信封，客户端须先辨认媒体类型。中途断开时丢弃不完整暂存文件。
