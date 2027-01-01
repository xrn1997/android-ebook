# 公开评论接口协议

> **状态：生效（2026-10-21）。**

公开评论通过 `comment_key` 跨书源聚合。书库内限授权读者访问的讨论使用[自建书库协议](library-sync-v1.md)。两套接口不共享评论标识。

## 1. 键的格式

客户端从匹配书名和作者计算作品键。服务端将键视为不透明字符串，按完整值匹配，无需解析书名或查询书库。

```text
title  = normalize(匹配书名)
author = normalize(匹配作者)
input  = len(title) + ":" + title + len(author) + ":" + author
作品键  = "ck1:" + hexLower(SHA-256(UTF-8(input)))
章评键  = 作品键 + "#" + 持久章序号
```

- `normalize` 去掉 `《》「」『』〈〉`，把全角 ASCII 和全角空格转成半角，逐字符转小写，去掉首尾空白，把连续空白折成一个空格。缺省作者和[作者占位词](../../lib_book_common/src/main/java/com/ebook/common/domain/CommentKey.kt)归为空串。
- `len` 取 UTF-16 代码单元数的十进制表示。长度前缀区分书名和作者的分界。改变归一化或编码规则时必须递增版本前缀。
- 章序号从 0 开始，取 `durChapterIndex`。目录有缺号时，序号为 `[0, 2]` 的第二章使用 `#2`。

## 2. HTTP 接口

响应信封含 `code`、`error` 和 `data`。成功码为 `00000`。仅查询章节评论无需登录，其他接口使用登录身份。

| 方法与路径 | 输入 | 成功载荷 |
| --- | --- | --- |
| `GET /api/comments` | 查询参数 `comment_keys`、`page`、`page_size` | 匹配任一完整键的评论页 |
| `GET /api/comments/my` | 查询参数 `page`、`page_size` | 本人的评论页 |
| `POST /api/comments` | 必填 `comment_key`、`content`，可选 `chapter_name`、`book_name` 展示快照 | 含服务端分配的 `id`、`user` 和 `add_time` 的评论 |
| `DELETE /api/comments/{id}` | 仅本人可删，非本人返回 `A0303`，评论不存在返回 `A0304` | `null` |
| `POST /api/comments/migrate` | `old_key` 可为空，`new_key` 必填。键最长 200 字节，新旧键相同返回 `A0305` | `{"migrated_count": 3}`，仅更新本人键值恰好等于 `old_key` 的记录 |

评论页包含 `items`、`total`、`page` 和 `page_size`。服务端默认从第 1 页起，每页 10 条。内嵌作者包含 `uid`、`username`、`nickname`、`avatar`。新评论应有 `comment_key`，旧记录可为空。

`comment_keys` 用逗号分隔，最多接受 50 个键，超限返回 `A0400`。带键时查询并集。过渡期旧客户端仅带 `chapter_url` 时按旧列查询。两者都缺省时返回全站最新评论。

## 3. 客户端行为

- **读取**。从同一份书架条目快照取主键与历史关联键，逐个追加章序号。试读按当前书名与作者计算作品键。主键优先，过滤空白、去重后取前 50 个。页面间只传评论键和有长度限制的书名、章名，不传章节地址。无键时本地返回空页。章节评论和我的评论均按整页继续、短页结束。
- **发表**。入口用 `PRIMARY_COMMENT_KEY` 单独指定写入键。只有一个读键时允许沿用它。缺少有效归属时隐藏输入栏，禁止按列表位置猜测主键。书名与章名快照各保留前 200 个 Unicode 码点。正文不能为空白，最多 1000 个码点，超限保留原稿供编辑。
- **校准**。本地事务核对原条目、更新匹配信息、切换主键并保留旧关联。仅在主键改变且仍为同一登录时请求迁移本人作品评论。章评键含序号，仍经旧关联读取。远端失败不回滚本地校准。

请求声明见 [CommentService](../../lib_ebook_api/src/main/java/com/ebook/api/service/comment/CommentService.kt)，字段映射见 [Comment](../../lib_ebook_api/src/main/java/com/ebook/api/entity/Comment.kt)，调用行为见 [CommentRepository](../../lib_book_common/src/main/java/com/ebook/common/repository/CommentRepository.kt)。

## 4. 服务端兼容

评论表增加可空的 `comment_key` 和索引，旧版过渡期保留 `chapter_url` 列、查询参数和响应字段。`book_name` 仅供展示。旧客户端退出后才可移除旧字段。

管理员删除评论和批量改键分别走后台的 `DELETE /admin/api/comments/{id}` 和 `POST /admin/api/comments/rehash`。批量改键要求旧键非空，作用于所有作者。
