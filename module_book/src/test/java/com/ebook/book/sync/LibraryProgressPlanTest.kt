package com.ebook.book.sync

import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryPosition
import com.ebook.book.reader.ReaderTextAnchor
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.event.DBCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryProgressPlanTest {
    private val digest = "d".repeat(64)
    private val book = LibraryBook(9, "同名书", "佚名", "epub", digest, 321, "", "", false)
    private val network = book.copy(format = "network", sha256 = "", url = "https://a.test/book", sourceTag = "https://a.test")
    private val anchor = requireNotNull(ReaderTextAnchor.at("甲📘第二节正文", 3))

    private fun shelf(link: Boolean = false): BookShelfEntity {
        val tag = if (link) network.sourceTag else BookShelfEntity.LOCAL_TAG
        val note = if (link) network.url else "local-file-id"
        val chapters = listOf(0, 4, 9).map {
            val ref = if (link) "$tag/chapter?id=$it&token=secret" else "books/$note/c$it.txt"
            ChapterListEntity(note, it, ref, "第 $it 节", tag)
        }
        return BookShelfEntity(
            noteUrl = note, durChapter = 1, durChapterPage = 38, tag = tag, bookFormat = if (link) null else "EPUB",
            originalSha256 = if (link) null else digest,
            chapterList = chapters, progressRef = chapters[1].contentRef,
            progressOffset = anchor.offset, progressContext = anchor.contextSha256,
        )
    }

    private fun position(row: BookShelfEntity) = requireNotNull(ChapterPosition.local(row))
    private fun remote(row: BookShelfEntity) = LibraryPosition(book.id, 2, position(row).locator(), "2026-11-01T10:00:00Z")

    @Test
    fun `同名文件和异源网络书不可串用，获授权的读者也可以同步自己的位置`() {
        val local = shelf()
        assertTrue(book.matches(local))
        assertFalse(book.copy(format = "txt").matches(local))
        assertFalse(book.copy(format = "pdf").matches(local))
        assertFalse(book.matches(local.copy(originalSha256 = null)))
        assertFalse(book.matches(local.copy(originalSha256 = "0".repeat(64))))
        val web = shelf(link = true)
        assertTrue(network.matches(web))
        assertFalse(network.matches(web.copy(tag = "https://b.test")))
        assertFalse(network.matches(web.copy(noteUrl = "https://a.test/another")))
        assertFalse(network.copy(url = "https://b.test/book").matches(web.copy(noteUrl = "https://b.test/book")))
        assertTrue(ProgressReview.compare(book, null, local).canUpload)
    }

    @Test
    fun `chapter v1 协议示例与实际展示串和服务器回执一致`() {
        val text = ChapterContent("第二章", listOf("📘abc")).displayText
        val position = ChapterPosition(1, "第二章", 4, null, ReaderTextAnchor.at(text, 4))
        assertEquals("""{"kind":"chapter","version":1,"chapter_index":1,"chapter_name":"第二章","chapter_ordinal":4,"offset_utf16":4,"context_sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}""", position.locator().toString())
        assertEquals(position, ChapterPosition.parse(book, position.locator()))
    }

    @Test
    fun `稀疏持久化章号与目录位置分开传递，恢复只构造新快照`() {
        val from = shelf()
        val json = position(from).locator()
        assertEquals(JsonPrimitive(4), json["chapter_ordinal"])
        assertEquals(JsonPrimitive(1), json["chapter_index"])
        listOf("local-file-id", "books/", "正文").forEach { piece ->
            assertFalse(json.toString().contains(piece))
        }
        assertFalse(json.containsKey("page"))
        assertEquals(position(from), ChapterPosition.parse(book, json))
        val other = shelf().copy(chapterList = from.chapterList.drop(1))
        val target = requireNotNull(position(from).resolve(other))
        val resume = target.resume(other)
        assertEquals(0, resume.shelf.durChapter)
        assertEquals(DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN, resume.shelf.durChapterPage)
        assertNull(resume.shelf.progressRef)
        assertEquals(anchor, resume.anchor)
        assertEquals(38, other.durChapterPage)
        assertEquals(1, other.durChapter)
    }

    @Test
    fun `网络目录重排按链接摘要重定位，路径和查询参数不进入进度`() {
        val web = shelf(link = true)
        val json = position(web).locator()
        assertFalse(json.toString().contains("https://"))
        assertFalse(json.toString().contains("secret"))
        val decoded = requireNotNull(ChapterPosition.parse(network, json))
        val destination = web.copy(chapterList = web.chapterList.drop(1))
        assertEquals(ProgressTarget(0, anchor, false), decoded.resolve(destination))
        assertNull(ChapterPosition.parse(book, json))
        assertNull(ChapterPosition.parse(network, position(shelf()).locator()))
    }

    @Test
    fun `链接变动只允许唯一同名章降级到章首，重名或缺章时不猜`() {
        val web = shelf(true)
        val changed = web.chapterList[1].copy(contentRef = "https://a.test/changed")
        val other = web.copy(chapterList = listOf(changed))
        val original = position(web)
        assertEquals(ProgressTarget(0, null, true), original.resolve(other))
        assertNull(original.resolve(other.copy(chapterList = listOf(changed, changed.copy(contentRef = "b")))))
        assertNull(original.resolve(other.copy(chapterList = listOf(web.chapterList[0]))))
        assertNull(original.resolve(other.copy(chapterList = listOf(changed.copy(tag = "foreign")))))
    }

    @Test
    fun `旧页码和异章位置仅可传章节，未改动时不重复上传`() {
        val local = shelf()
        val old = local.copy(progressRef = null, progressOffset = null, progressContext = null)
        assertNull(position(old).anchor)
        assertNull(position(local.copy(progressRef = "another")).anchor)
        assertFalse(position(old).locator().containsKey("offset_utf16"))
        assertFalse(ProgressReview.compare(book, remote(local), local).canUpload)
        assertTrue(ProgressReview.compare(book, remote(local), old).canUpload)
        assertFalse(ProgressReview.compare(book, null, local.copy(originalSha256 = null)).canUpload)
    }

    @Test
    fun `不认识的客户端扩展、非法数字或残缺摘要不可用于阅读或覆盖`() {
        val local = shelf()
        val saved = remote(local)
        listOf(
            "version" to JsonPrimitive(2), "kind" to JsonPrimitive("cfi"),
            "chapter_index" to JsonPrimitive(-1), "chapter_index" to JsonPrimitive("0"),
            "chapter_name" to JsonPrimitive(" "), "offset_utf16" to JsonPrimitive(-1),
            "offset_utf16" to JsonPrimitive(4_000_000_000L), "context_sha256" to JsonPrimitive("bad"),
            "new_extension" to JsonPrimitive("unrecognized"),
        ).forEach { field ->
            val foreign = saved.copy(locator = JsonObject(saved.locator + field))
            val plan = ProgressReview.compare(book, foreign, local)
            assertTrue(field.first, plan.unsupported)
            assertFalse(field.first, plan.canUpload)
            assertNull(field.first, plan.target)
        }
        assertNull(ChapterPosition.parse(book, JsonObject(saved.locator - "context_sha256")))
    }
}
