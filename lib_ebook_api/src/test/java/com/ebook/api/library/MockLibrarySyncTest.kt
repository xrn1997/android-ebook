package com.ebook.api.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.utils.CoroutineAdapter.ApiException
import com.ebook.api.utils.NetworkModule
import com.ebook.api.utils.TestAssetManager
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MockLibrarySyncTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun library(): LibrarySync = MockLibrarySync(
        context,
        NetworkModule.providesNetworkJson(),
        TestAssetManager { File("src/main/assets", it).inputStream() },
    )

    private suspend fun assertCode(code: String, action: suspend () -> Unit) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertEquals("操作应返回 $code，实际为 $failure", code, (failure as? ApiException)?.code)
    }

    @Test
    fun `无内置书源，重复提交不升版，冲突保留远端内容直到显式确认当前版本`() = runTest {
        val sync = library()
        assertTrue(sync.sources().isEmpty())
        suspend fun save(rule: String, version: Long, id: Long = 0) =
            sync.saveSource("样例", "https://example.org", "android", rule, version, id)
        val v1 = """{"url":"https://example.org"}"""
        val v2 = """{"url":"https://example.org","n":2}"""
        val first = save(v1, 0L)
        assertEquals(1L, first.revision)
        assertEquals(1L, save(v1, 0L).revision)
        assertNull(sync.sources().single().ruleJson)

        val error = runCatching { save(v2, 0L) }.exceptionOrNull()
        assertEquals("A0409", (error as ApiException).code)
        assertEquals(v1, sync.source(first.id).ruleJson)
        val second = save(v2, first.revision, first.id)
        assertEquals(first.id, second.id)
        assertEquals(2L, second.revision)
        assertEquals(v2, sync.source(first.id).ruleJson)
        assertEquals(first, sync.sourceRevision(first.id, first.revision))
        assertCode("A0404") { sync.sourceRevision(first.id, 3) }
    }

    @Test
    fun `书源先核对修订再拒绝关联删除，删掉网络书后可连历史一并清理`() = runTest {
        val sync = library()
        val source = sync.saveSource("甲", "a", "android", """{"url":"a"}""", 0)
        val head = sync.saveSource("乙", "a", "android", """{"url":"a","n":2}""", 1, source.id)
        val link = sync.saveLink("书", "", "a", "https://example.org/1")
        assertCode("A0400") { sync.deleteSource(head.id, 0) }
        assertCode("A0409") { sync.deleteSource(source.id, source.revision) }
        assertCode("A0412") { sync.deleteSource(head.id, head.revision) }
        assertEquals(source, sync.sourceRevision(source.id, source.revision))
        sync.deleteBook(link.id)
        sync.deleteSource(head.id, head.revision)
        assertTrue(sync.sources().isEmpty())
        assertCode("A0404") { sync.sourceRevision(source.id, source.revision) }
        assertCode("A0404") { sync.deleteSource(head.id, head.revision) }
    }

    @Test
    fun `逐书授权按编号排序去重，撤销和删除只清理目标书`() = runTest {
        val sync = library()
        sync.saveSource("甲", "a", "android", """{"url":"a"}""", 0)
        val one = sync.saveLink("一", "", "a", "https://example.org/1").id
        val two = sync.saveLink("二", "", "a", "https://example.org/2").id
        sync.share(one, 51, true)
        sync.share(one, 8, true)
        sync.share(one, 51, true)
        sync.share(two, 51, true)
        assertEquals(listOf(8L, 51L), sync.grants(one).map { it.userId })
        assertTrue(sync.grants(one).all { it.username.isNotBlank() })
        sync.share(one, 51, false)
        assertEquals(8L, sync.grants(one).single().userId)
        assertCode("A0400") { sync.share(one, 1, true) }
        sync.deleteBook(one)
        assertCode("A0404") { sync.book(one) }
        assertCode("A0404") { sync.grants(one) }
        assertCode("A0404") { sync.share(one, 8, false) }
        assertEquals(51L, sync.grants(two).single().userId)
    }

    @Test
    fun `上传后清理输入文件仍可取回，重复上传复用同一本书和讨论`() = runTest {
        val sync = library()
        val file = File(context.cacheDir, "upload.txt").apply { writeText("第一章") }
        val original = sync.upload(file, "样例", "作者", "txt")
        val post = sync.comment(original.id, "开篇")
        assertEquals(1L, post.userId)
        val again = sync.upload(file, "样例", "作者", "txt")
        assertEquals(original, again)
        assertEquals(listOf(original), sync.books())
        assertEquals(original, sync.book(original.id))
        assertTrue(file.delete())
        sync.download(again, file)
        assertEquals("第一章", file.readText())
        assertEquals(listOf(post), sync.comments(again.id))
        sync.deleteComment(again.id, post.id)
        assertTrue(sync.comments(original.id).isEmpty())
    }

    @Test
    fun `阅读位置按书核对当前基线，拒绝空位置和过期覆盖，删书后原件与位置失效`() = runTest {
        val sync = library()
        val file = File(context.cacheDir, "upload.txt").apply { writeText("第一章") }
        val book = sync.upload(file, "样例", "作者", "txt")
        val first = Json.parseToJsonElement("""{"chapter":0}""").jsonObject
        val next = Json.parseToJsonElement("""{"chapter":1}""").jsonObject
        assertNull(sync.position(book.id))
        assertCode("A0400") { sync.savePosition(book.id, 0, JsonObject(emptyMap())) }
        val oversized = Json.parseToJsonElement("""{"x":"${"汉".repeat(5459)}"}""").jsonObject
        assertEquals(16 * 1024 + 1, oversized.toString().toByteArray().size)
        assertCode("A0400") { sync.savePosition(book.id, 0, oversized) }
        val saved = sync.savePosition(book.id, 0, first)
        assertEquals(1L, saved.revision)
        assertEquals(next, sync.savePosition(book.id, saved.revision, next).locator)
        assertCode("A0409") { sync.savePosition(book.id, saved.revision, first) }
        assertEquals(2L, sync.position(book.id)?.revision)
        assertEquals(next, sync.position(book.id)?.locator)
        sync.deleteBook(book.id)
        assertCode("A0404") { sync.position(book.id) }
        assertCode("A0404") { sync.savePosition(book.id, 2, next) }
        assertCode("A0404") { sync.download(book, File(context.cacheDir, "again.txt")) }
        assertEquals("第一章", file.readText())
    }

    @Test
    fun `离线导出含各修订和原件及评论，不打包 OPDS 密钥`() = runTest {
        val sync = library()
        val issued = sync.issueKey("客厅阅读器")
        assertTrue(!issued.secret.isNullOrBlank())
        assertNull(sync.keys().single().secret)
        val source = sync.saveSource("甲", "a", "android", """{"url":"a"}""", 0)
        sync.saveSource("甲", "a", "android", """{"url":"a","n":2}""", 1, source.id)
        val file = File(context.cacheDir, "source.txt").apply { writeText("第一章") }
        val book = sync.upload(file, "样例", "作者", "txt")
        sync.comment(book.id, "讨论")
        val locator = Json.parseToJsonElement("""{"nested":{"chapter":5}}""").jsonObject
        sync.savePosition(book.id, 0, locator)
        val archive = File(context.cacheDir, "library.zip")
        sync.archive(archive)
        ZipFile(archive).use { zip ->
            fun read(path: String) = zip.getInputStream(zip.getEntry(path)).bufferedReader().use { it.readText() }
            val raw = read("manifest.json")
            assertTrue(!raw.contains(requireNotNull(issued.secret)))
            val manifest = NetworkModule.providesNetworkJson().parseToJsonElement(raw).jsonObject
            assertEquals(2, manifest.getValue("sources").jsonArray.size)
            val position = manifest.getValue("positions").jsonArray.single().jsonObject
            assertEquals(book.id.toString(), position.getValue("book_id").toString())
            assertEquals("1", position.getValue("revision").toString())
            val encoded = position.getValue("locator").jsonPrimitive
            assertTrue(encoded.isString)
            assertEquals(locator, Json.parseToJsonElement(encoded.content))
            val comment = manifest.getValue("comments").jsonArray.single().jsonObject
            assertEquals(book.id.toString(), comment.getValue("book_id").toString())
            assertEquals("第一章", read("books/${book.sha256}.txt"))
        }
        sync.revokeKey(issued.id)
        assertTrue(sync.keys().isEmpty())
    }
}
