package com.ebook.api.service.comment

import com.ebook.api.entity.Comment
import com.ebook.api.entity.CommentMigrateResponse
import com.ebook.api.entity.CommentPage
import com.ebook.api.utils.MockAssets
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.dto.RespDTO
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 我的评论和章节评论是同一批记录的不同视图，写入后同时可见。 */
@Singleton
class MockCommentNetwork @Inject constructor(private val assets: MockAssets) : CommentDataSource {
    private val mutex = Mutex()
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private var lastId = 0L
    private val comments by lazy {
        val page = requireNotNull(assets.read<RespDTO<CommentPage>>("chapter_comments.json").data)
        lastId = page.items.maxOfOrNull { it.id } ?: 0L
        page.items.sortedByDescending { it.addTime }.toMutableList()
    }

    private suspend fun <T> access(block: MutableList<Comment>.() -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { comments.block() } }

    override suspend fun addComment(comment: Comment): RespDTO<Comment> = access {
        if (comment.commentKey.isNullOrBlank() || comment.content.isNullOrBlank()) {
            return@access RespDTO(code = "A0400", error = "评论缺少归属或正文")
        }
        val posted = comment.copy(
            id = ++lastId,
            user = assets.user.copy(email = ""),
            addTime = ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).format(time),
        )
        add(0, posted)
        RespDTO(code = ErrorCode.SUCCESS.code, data = posted)
    }

    override suspend fun deleteComment(id: Long): RespDTO<Unit> = access {
        val row = firstOrNull { it.id == id }
            ?: return@access RespDTO(code = "A0304", error = "评论不存在")
        if (row.user.id != assets.user.id) {
            return@access RespDTO(code = "A0303", error = "无权删除他人的评论")
        }
        remove(row)
        RespDTO(code = ErrorCode.SUCCESS.code)
    }

    override suspend fun getMyComments(page: Int, pageSize: Int): RespDTO<CommentPage> = access {
        filter { it.user.id == assets.user.id }.page(page, pageSize)
    }

    override suspend fun getComments(
        commentKeys: List<String>,
        page: Int,
        pageSize: Int,
    ): RespDTO<CommentPage> = access {
        val keys = commentKeys.toSet()
        filter { it.commentKey in keys }.page(page, pageSize)
    }

    override suspend fun migrateMyComments(oldKey: String, newKey: String): RespDTO<CommentMigrateResponse> = access {
        if (newKey.isEmpty() || oldKey.encodeToByteArray().size > 200 || newKey.encodeToByteArray().size > 200) {
            return@access RespDTO(code = "A0400", error = "评论聚合键无效")
        }
        if (oldKey == newKey) return@access RespDTO(code = "A0305", error = "新旧聚合键相同")
        var moved = 0
        forEachIndexed { index, comment ->
            if (comment.user.id == assets.user.id && comment.commentKey.orEmpty() == oldKey) {
                this[index] = comment.copy(commentKey = newKey)
                moved++
            }
        }
        RespDTO(code = ErrorCode.SUCCESS.code, data = CommentMigrateResponse(migratedCount = moved))
    }

    private fun List<Comment>.page(page: Int, pageSize: Int): RespDTO<CommentPage> {
        val number = page.coerceAtLeast(1)
        val limit = pageSize.coerceAtLeast(1)
        val start = ((number - 1L) * limit).coerceAtMost(size.toLong()).toInt()
        val items = asSequence().drop(start).take(limit).toList()
        return RespDTO(code = ErrorCode.SUCCESS.code, data = CommentPage(items, size.toLong(), number, limit))
    }
}
