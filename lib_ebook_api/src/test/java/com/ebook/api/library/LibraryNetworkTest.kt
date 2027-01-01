package com.ebook.api.library

import com.ebook.api.entity.SourceFormat
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.RetrofitBuilder
import com.ebook.api.testfixture.apiAdapter
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressNotConfiguredException
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.service.user.MissingPayloadException
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.api.utils.NetworkModule
import com.xrn1997.common.di.AuthInterceptor
import com.xrn1997.common.di.TokenHolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 真 Retrofit 和地址快照，只有 HTTP 出口换成按顺序回放的服务端响应。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryNetworkTest {
    @get:Rule val folder = TemporaryFolder()
    private val json = NetworkModule.providesNetworkJson()
    private val sent = mutableListOf<Request>()
    private val responses = ArrayDeque<ResponseBody>()
    private val logs = mutableListOf<String>()
    private val holder = TokenHolder().apply { setToken("old") }
    private val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val book = LibraryBook(5, "甲", "乙", "txt", abc, 3, "", "", true)
    private val client = OkHttpClient.Builder()
        .addInterceptor(AuthInterceptor(holder, setOf("sync.example")))
        .addInterceptor(HttpLoggingInterceptor { logs += it }.apply {
            level = HttpLoggingInterceptor.Level.BODY
            redactHeader("Authorization")
        })
        .addInterceptor { chain ->
            sent += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(responses.removeFirst()).build()
        }.build()

    private fun reply(data: String) {
        responses += """{"code":"00000","error":"","data":$data}"""
            .toResponseBody("application/json".toMediaType())
    }

    private fun reject(code: String) {
        responses += """{"code":"$code","error":"拒绝","data":null}"""
            .toResponseBody("application/json; charset=utf-8".toMediaType())
    }

    private fun Request.content() = Buffer().also { body!!.writeTo(it) }.readUtf8()

    private fun library(configured: Boolean = true): LibraryNetwork {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (configured) ServerAddressStore(context).save(ServerAddress.parse("https://sync.example")!!)
        val adapter = apiAdapter {
            holder.setToken("new")
            true
        }
        return LibraryNetwork(RetrofitBuilder({ client }, json), ServerAddressStore(context), adapter, json)
    }

    @Test
    fun `未配置服务器时不发出请求`() = runTest {
        val sync = library(configured = false)
        val failure = runCatching { sync.books() }.exceptionOrNull()
        assertTrue(failure is ServerAddressNotConfiguredException)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `书源清单沿服务端的长整型游标取到最后一页且不依赖规则正文`() = runTest {
        reply("""{"items":[{"id":4200000000,"name":"甲","tag":"a","dialect":"android","revision":4,"sha256":"a"}],"next_after":4200000000}""")
        reply("""{"items":[{"id":4200000012,"name":"乙","tag":"b","dialect":"legado","revision":7,"sha256":"b"}],"next_after":0}""")

        val sources = library().sources()
        assertEquals(listOf("甲", "乙"), sources.map { it.name })
        assertEquals(SourceFormat.NATIVE.libraryDialect, sources.first().dialect)
        assertEquals(SourceFormat.SCRIPT.libraryDialect, sources.last().dialect)
        assertEquals(7L, sources.last().revision)
        assertNull(sources.last().ruleJson)
        assertEquals(
            listOf("https://sync.example/api/v1/library/sources?after=0",
                "https://sync.example/api/v1/library/sources?after=4200000000"),
            sent.map { it.url.toString() },
        )
    }

    @Test
    fun `书源原文不经重排且首次上传显式携带零版本，冲突不重试`() = runTest {
        val rule = """{ "书": "例" }"""
        val hash = "e300d92db748d5c0796a79f1628f4df8ea3e43e499183b3cbfe290044ea686f9"
        val detail = """{"id":3,"name":"甲","tag":"a","dialect":"android","revision":4,"sha256":"$hash","rule_json":"{ \"书\": \"例\" }"}"""
        reply(detail)
        reject("A0409")
        reply(detail.replace(hash, "bad"))
        val sync = library()
        assertEquals(rule, sync.source(3).ruleJson)
        val failure = runCatching { sync.saveSource("甲", "a", "android", rule, 0) }.exceptionOrNull()
        assertEquals("A0409", (failure as CoroutineAdapter.ApiException).code)
        assertEquals("POST", sent[1].method)
        val payload = json.parseToJsonElement(sent[1].content()).jsonObject
        assertEquals("0", payload.getValue("base_revision").jsonPrimitive.content)
        assertEquals("0", payload.getValue("base_source_id").jsonPrimitive.content)
        assertEquals(rule, payload.getValue("rule_json").jsonPrimitive.content)
        val corrupt = runCatching { sync.source(3) }.exceptionOrNull()
        assertTrue(corrupt is LibraryIntegrityException)
        reply(detail)
        assertEquals(4L, sync.saveSource("甲", "a", "android", rule, 3, 3).revision)
        val update = json.parseToJsonElement(sent.last().content()).jsonObject
        assertEquals("3", update.getValue("base_source_id").jsonPrimitive.content)
        assertEquals("3", update.getValue("base_revision").jsonPrimitive.content)
        assertEquals(4, sent.size)
    }

    @Test
    fun `指定版本获取书源后必须核对来源编号、修订号和规则原文的摘要`() = runTest {
        val hash = "f5a9c115ed4c3b751dad83bb788e4d2393097a977e657fffee8d1d5749fa40b6"
        val entry = """{"id":23,"name":"甲","tag":"a","dialect":"android","revision":2,"sha256":"$hash","rule_json":"{\"url\":\"a\"}"}"""
        val sync = library()
        reply(entry)
        val history = sync.sourceRevision(23, 2)
        assertEquals("""{"url":"a"}""", history.ruleJson)
        assertEquals(2L, history.revision)
        assertEquals("https://sync.example/api/v1/library/sources/23?revision=2", sent.single().url.toString())
        for (invalid in listOf(
            entry.replace("\"id\":23", "\"id\":24"),
            entry.replace("\"revision\":2", "\"revision\":3"),
            entry.replace(hash, "bad"),
        )) {
            reply(invalid)
            val failure = runCatching { sync.sourceRevision(23, 2) }.exceptionOrNull()
            assertTrue("不匹配的历史版本未被拒绝 $invalid", failure is LibraryIntegrityException)
            assertEquals("2", sent.last().url.queryParameter("revision"))
        }
    }

    @Test
    fun `删除书源必须带基线，仍被引用或版本过期交给调用方处理，删除书籍不携带基线`() = runTest {
        val sync = library()
        for (code in listOf("A0412", "A0409")) {
            reject(code)
            val rejected = runCatching { sync.deleteSource(23, 4) }.exceptionOrNull()
            assertEquals(code, (rejected as CoroutineAdapter.ApiException).code)
        }
        reply("""{"deleted":true}""")
        reply("""{"deleted":true}""")
        sync.deleteBook(88)
        sync.deleteSource(23, 4)
        assertTrue(sent.all { it.method == "DELETE" })
        val source = "https://sync.example/api/v1/library/sources/23?base_revision=4"
        assertEquals(listOf(source, source, "https://sync.example/api/v1/library/books/88", source),
            sent.map { it.url.toString() })
        reply("""{"deleted":false}""")
        val failed = runCatching { sync.deleteBook(99) }.exceptionOrNull()
        assertTrue(failed is LibraryIntegrityException)
        assertEquals("/api/v1/library/books/99", sent.last().url.encodedPath)
    }

    @Test
    fun `书目分页拒绝跨页重复与页内倒序的书籍编号`() = runTest {
        val sync = library()
        fun page(ids: List<Long>, after: Long = 0) {
            val items = json.encodeToString(ids.map { book.copy(id = it) })
            reply("""{"items":$items,"next_after":$after}""")
        }
        page(listOf(2, 7), after = 7)
        page(listOf(7, 9))
        assertTrue(runCatching { sync.books() }.exceptionOrNull() is LibraryIntegrityException)
        assertEquals(listOf("0", "7"), sent.map { it.url.queryParameter("after") })
        page(listOf(3, 1))
        assertTrue(runCatching { sync.books() }.exceptionOrNull() is LibraryIntegrityException)
    }

    @Test
    fun `授权清单按读者编号分页，越权时保留权限错误`() = runTest {
        reply("""{"items":[{"user_id":55,"username":"甲"}],"next_after":55}""")
        reply("""{"items":[{"user_id":61,"username":"乙"}],"next_after":0}""")
        val sync = library()
        assertEquals(listOf(LibraryGrant(55, "甲"), LibraryGrant(61, "乙")), sync.grants(88))
        assertEquals(listOf("0", "55"), sent.map { it.url.queryParameter("after") })
        assertTrue(sent.all { it.method == "GET" && it.url.encodedPath == "/api/v1/library/books/88/grants" })
        reject("A0404")
        val denied = runCatching { sync.grants(90) }.exceptionOrNull()
        assertEquals("A0404", (denied as CoroutineAdapter.ApiException).code)
        assertEquals("/api/v1/library/books/90/grants", sent.last().url.encodedPath)
    }

    @Test
    fun `进度页按 ID 读取单本书并拒绝错误书目或撤权后的响应`() = runTest {
        reply(json.encodeToString(LibraryBook.serializer(), book))
        reply(json.encodeToString(LibraryBook.serializer(), book.copy(id = 99)))
        reject("A0404")
        val sync = library()
        assertEquals(book, sync.book(book.id))
        val mismatch = runCatching { sync.book(book.id) }.exceptionOrNull()
        assertTrue(mismatch is LibraryIntegrityException)
        val denied = runCatching { sync.book(book.id) }.exceptionOrNull()
        assertEquals("A0404", (denied as CoroutineAdapter.ApiException).code)
        assertEquals(3, sent.size)
        assertTrue(sent.all { it.method == "GET" && it.url.encodedPath == "/api/v1/library/books/5" })
    }

    @Test
    fun `只有当前书的零修订空位置表示尚未记录，未授权查询保留业务码`() = runTest {
        reply("""{"book_id":5,"revision":0,"locator":null,"updated_at":null}""")
        reject("A0404")
        val sync = library()

        assertNull(sync.position(book.id))
        val denied = runCatching { sync.position(7) }.exceptionOrNull()
        assertEquals("A0404", (denied as CoroutineAdapter.ApiException).code)
        assertEquals(
            listOf("/api/v1/library/books/5/position", "/api/v1/library/books/7/position"),
            sent.map { it.url.encodedPath },
        )
        assertTrue(sent.all { it.method == "GET" })
        reply("null")
        val missing = runCatching { sync.position(book.id) }.exceptionOrNull()
        assertTrue(missing is MissingPayloadException)
        assertEquals("/api/v1/library/books/5/position", sent.last().url.encodedPath)
    }

    @Test
    fun `进度按原生对象往返，保留未知嵌套字段与零基线，过期后不改基线重试`() = runTest {
        val raw = """{"chapter":0,"other":{"marks":[1,null,"二"],"color":false}}"""
        val locator = json.parseToJsonElement(raw).jsonObject
        val instant = "2026-12-19T08:30:00.123+08:00"
        val data = """{"book_id":5,"revision":1,"locator":$raw,"updated_at":"$instant"}"""
        reply(data)
        reply(data)
        reject("A0409")
        val sync = library()
        val saved = sync.savePosition(book.id, 0, locator)
        assertEquals(LibraryPosition(5, 1, locator, instant), saved)
        assertEquals(saved, sync.position(book.id))
        val stale = runCatching { sync.savePosition(book.id, 0, locator) }.exceptionOrNull()
        assertEquals("A0409", (stale as CoroutineAdapter.ApiException).code)
        assertEquals(listOf("PUT", "GET", "PUT"), sent.map { it.method })
        assertTrue(sent.all { it.url.encodedPath == "/api/v1/library/books/5/position" })
        assertEquals(
            json.parseToJsonElement("""{"base_revision":0,"locator":$raw}"""),
            json.parseToJsonElement(sent.first().content()),
        )
    }

    @Test
    fun `chapter v1 请求与服务端示例一致且错误回执不能报为上传成功`() = runTest {
        val raw = """{"kind":"chapter","version":1,"chapter_index":1,"chapter_name":"第二章","chapter_ordinal":4,"offset_utf16":4,"context_sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}"""
        val locator = json.parseToJsonElement(raw).jsonObject
        val response = """{"book_id":5,"revision":1,"locator":$raw,"updated_at":"2026-12-19T08:30:00Z"}"""
        reply(response)
        reply(response.replace("\"revision\":1", "\"revision\":2"))
        reply(response.replace("第二章", "第三章"))
        val api = library()
        assertEquals(locator, api.savePosition(5, 0, locator).locator)
        assertEquals("""{"base_revision":0,"locator":$raw}""", sent.single().content())
        repeat(2) {
            val error = runCatching { api.savePosition(5, 0, locator) }.exceptionOrNull()
            assertTrue(error is LibraryIntegrityException)
            assertEquals("PUT", sent.last().method)
        }
        assertEquals(3, sent.size)
    }

    @Test
    fun `刚好达到字节上限的阅读位置不会因额外缩进超限`() = runTest {
        val raw = """{"x":"${"汉".repeat(5458)}aa"}"""
        assertEquals(16 * 1024, raw.toByteArray().size)
        reply("""{"book_id":5,"revision":13,"locator":$raw,"updated_at":"2026-12-19T01:00:00Z"}""")
        val locator = json.parseToJsonElement(raw).jsonObject
        val saved = library().savePosition(book.id, 12, locator)
        assertEquals(locator, saved.locator)
        assertTrue(sent.single().content().contains(raw))
    }

    @Test
    fun `拒绝串书或不完整的位置，保存回执禁止返回零修订`() = runTest {
        val sync = library()
        val empty = """{"book_id":5,"revision":0,"locator":null,"updated_at":null}"""
        val valid = """{"book_id":5,"revision":1,"locator":{"page":1},"updated_at":"2026-12-19T01:00:00Z"}"""
        for (invalid in listOf(
            empty.replace("5", "6"),
            empty.replace("0", "1"),
            valid.replace("5", "6"),
            valid.replace("\"revision\":1", "\"revision\":0"),
            valid.replace("""{"page":1}""", "{}"),
            valid.replace("2026-12-19T01:00:00Z", "yesterday"),
        )) {
            reply(invalid)
            val failure = runCatching { sync.position(book.id) }.exceptionOrNull()
            assertTrue("位置不合法 $invalid，实际为 $failure", failure is LibraryIntegrityException)
            assertEquals("GET", sent.last().method)
        }
        reply(empty)
        val locator = json.parseToJsonElement("""{"page":1}""").jsonObject
        val failure = runCatching { sync.savePosition(book.id, 0, locator) }.exceptionOrNull()
        assertTrue(failure is LibraryIntegrityException)
        assertEquals("PUT", sent.last().method)
    }

    @Test
    fun `上传使用 multipart 文件与原文表单字段，下载遇到过期信封后重放并替换旧文件`() = runTest {
        reply("""{"id":5,"title":"甲","author":"乙","format":"txt","sha256":"$abc","size":3,"source_tag":"","url":"","owned":true}""")
        reject("A0230")
        responses += "abc".toResponseBody("text/plain".toMediaType())
        val sync = library()
        val file = folder.newFile("local.txt").apply { writeText("abc") }
        assertEquals(book, sync.upload(file, "甲", "乙", "txt"))
        val uploaded = sent.single()
        assertEquals("/api/v1/library/files", uploaded.url.encodedPath)
        val parts = uploaded.content()
        assertTrue(parts.contains("""name="file"; filename="book.txt""""))
        for ((name, value) in mapOf("title" to "甲", "author" to "乙", "format" to "txt", "file" to "abc")) {
            val part = parts.substringAfter("""name="$name"""").substringBefore("\r\n--")
            assertEquals(value, part.substringAfter("\r\n\r\n"))
        }
        file.writeText("old")
        sync.download(book, file)
        assertEquals(listOf("/api/v1/library/books/5/file", "/api/v1/library/books/5/file"),
            sent.drop(1).map { it.url.encodedPath })
        assertEquals(listOf("Bearer old", "Bearer new"), sent.drop(1).map { it.header("Authorization") })
        assertEquals("abc", file.readText())
    }

    @Test
    fun `摘要错误或文件增减时保留旧文件并清掉临时文件`() = runTest {
        val file = folder.newFile("old.txt").apply { writeText("old") }
        val sync = library()
        for (invalid in listOf("xyz", "abcd", "ab")) {
            responses += invalid.toResponseBody("text/plain".toMediaType())
            val failure = runCatching { sync.download(book, file) }.exceptionOrNull()
            assertTrue("文件 $invalid 应在内容校验时失败，实际为 $failure", failure is LibraryIntegrityException)
            assertEquals("old", file.readText())
            assertEquals(listOf(file), folder.root.listFiles()?.toList())
        }
    }

    @Test
    fun `未授权的下载只返回业务错误，响应不落盘`() = runTest {
        val destination = File(folder.root, "book.txt")
        reject("A0404")
        val sync = library()
        val failure = runCatching { sync.download(book, destination) }.exceptionOrNull()
        assertEquals("A0404", (failure as CoroutineAdapter.ApiException).code)
        assertEquals("/api/v1/library/books/5/file", sent.single().url.encodedPath)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `网络链接只作请求体，撤销授权显式传 false，评论增查删都限定在同一本书`() = runTest {
        val link = """{"id":7,"title":"甲","author":"","format":"network","sha256":"","size":0,"source_tag":"a","url":"https://other.example/1","owned":true}"""
        val post = """{"id":12,"book_id":7,"user_id":99,"username":"甲","content":"评","created_at":"2026-10-03T15:04:05Z"}"""
        reply(link)
        reply("""{"enabled":false}""")
        reply(post)
        reply("""{"items":[$post],"next_after":0}""")
        reply("""{"deleted":true}""")
        val sync = library()
        val saved = sync.saveLink("甲", "", "a", "https://other.example/1")
        sync.share(saved.id, 23, false)
        val comment = sync.comment(saved.id, "评")
        assertEquals(99L, comment.userId)
        assertEquals(comment, sync.comments(saved.id).single())
        sync.deleteComment(saved.id, comment.id)
        assertEquals("a", json.parseToJsonElement(sent.first().content()).jsonObject["source_tag"]?.jsonPrimitive?.content)
        assertEquals(json.parseToJsonElement("""{"enabled":false}"""), json.parseToJsonElement(sent[1].content()))
        assertTrue(sent.all { it.url.host == "sync.example" })
        assertEquals(listOf("POST links", "PUT books/7/grants/23", "POST books/7/comments",
            "GET books/7/comments", "DELETE books/7/comments/12"),
            sent.map { it.method + " " + it.url.encodedPath.removePrefix("/api/v1/library/") })
    }

    @Test
    fun `OPDS 凭据仅在创建时展示密钥，列表和日志不暴露密钥且撤销按编号提交`() = runTest {
        val key = """{"id":8,"name":"阅读器","created_at":"2026-11-12T12:00:00Z","secret":"issued-once"}"""
        reply(key)
        // 即使服务端异常回传密钥，客户端列表也不能带出。
        reply("[$key]")
        reply("""{"deleted":true}""")
        val sync = library()
        val issued = sync.issueKey("阅读器")
        assertEquals("issued-once", issued.secret)
        assertFalse(issued.toString().contains("issued-once"))
        assertEquals("Bearer old", sent.single().header("Authorization"))
        assertTrue("调试日志泄露 OPDS 凭据", logs.none { it.contains("issued-once") })
        assertEquals(issued.copy(secret = null), sync.keys().single())
        sync.revokeKey(issued.id)
        assertEquals(json.parseToJsonElement("""{"name":"阅读器"}"""), json.parseToJsonElement(sent.first().content()))
        assertEquals(listOf("POST opds-keys", "GET opds-keys", "DELETE opds-keys/8"),
            sent.map { it.method + " " + it.url.encodedPath.removePrefix("/api/v1/library/") })
    }

    private fun zip(path: String, content: String, original: String? = null, formats: List<String> = listOf("txt")): ByteArray {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use {
            it.putNextEntry(ZipEntry(path))
            it.write(content.toByteArray())
            if (original != null) for (format in formats) {
                it.putNextEntry(ZipEntry("books/$abc.$format"))
                it.write(original.toByteArray())
            }
        }
        return archive.toByteArray()
    }

    @Test
    fun `创建响应漏发密码时仍能用已知编号撤销`() = runTest {
        reply("""{"id":21,"name":"设备","created_at":"2026-11-12T12:00:00Z"}""")
        reply("""{"deleted":true}""")
        val sync = library()
        val key = sync.issueKey("设备")
        assertNull(key.secret)
        sync.revokeKey(key.id)
        assertEquals("/api/v1/library/opds-keys/21", sent.last().url.encodedPath)
    }

    @Test
    fun `备份校验中央目录和清单版本，出错不替换原件，过期刷新重放后才提交`() = runTest {
        val manifest = """{"version":1,"sources":[],"books":[],"positions":[],"comments":[]}"""
        val valid = zip("manifest.json", manifest)
        // 只改中央目录记录的 CRC，清单字节、版本和 ZIP 封口均保持有效。
        val badCrc = valid.clone().apply {
            val directory = ByteBuffer.wrap(this, size - 6, 4).order(ByteOrder.LITTLE_ENDIAN).int
            this[directory + 16] = (this[directory + 16].toInt() xor 1).toByte()
        }
        val destination = folder.newFile("export.zip").apply { writeText("old") }
        val sync = library()
        val mime = "application/zip".toMediaType()
        for (invalid in listOf(
            valid.copyOf(valid.size - 22),
            zip("elsewhere/manifest.json", """{"version":1}"""),
            zip("manifest.json", manifest.replace("version\":1", "version\":2")),
            badCrc,
            zip("manifest.json", """{"version":1,"books":"""),
        )) {
            responses += invalid.toResponseBody(mime)
            val failure = runCatching { sync.archive(destination) }.exceptionOrNull()
            assertTrue("备份校验失败的实际原因 $failure", failure is LibraryIntegrityException)
            assertEquals("old", destination.readText())
            assertEquals(listOf(destination), folder.root.listFiles()?.toList())
        }
        reject("A0230")
        responses += valid.toResponseBody(mime)
        sync.archive(destination)
        assertTrue(valid.contentEquals(destination.readBytes()))
        assertEquals(listOf("Bearer old", "Bearer new"), sent.takeLast(2).map { it.header("Authorization") })
        assertTrue(sent.all { it.method == "GET" && it.url.encodedPath == "/api/v1/library/export" })
    }
    @Test
    fun `缺清单字段、缺原件和等长错原件都不能替换备份，网络书无需文件`() = runTest {
        val destination = folder.newFile("export.zip").apply { writeText("previous") }
        val mime = "application/zip".toMediaType()
        val sync = library()
        val rule = """{"url":"s"}"""
        val source = LibrarySource(11, "源", "s", "android", 1, rule.ruleDigest(), rule)
        fun manifest(books: List<LibraryBook>, sources: List<LibrarySource> = listOf(source)) =
            """{"version":1,"sources":${json.encodeToString(sources)},"books":${json.encodeToString(books)},"positions":[],"comments":[]}"""
        val file = manifest(listOf(book))
        val link = book.copy(id = 6, format = "network", sha256 = "", size = 0, sourceTag = "s", url = "https://s/b")
        for (bad in listOf(
            zip("manifest.json", """{"version":1}"""),
            zip("manifest.json", manifest(listOf(link.copy(url = "")))),
            zip("manifest.json", manifest(listOf(link.copy(sourceTag = "")))),
            zip("manifest.json", manifest(listOf(link.copy(sourceTag = "other")))),
            zip("manifest.json", manifest(listOf(link, link.copy(id = 7)))),
            zip("manifest.json", manifest(listOf(link, link.copy(url = "https://s/other")))),
            zip("manifest.json", manifest(listOf(book, book.copy(id = 8, format = "epub"))), "abc", listOf("epub", "txt")),
            zip("manifest.json", manifest(emptyList(), listOf(source, source.copy(revision = 3)))),
            zip("manifest.json", manifest(emptyList(), listOf(source, source.copy(id = 12)))),
            zip("manifest.json", manifest(emptyList()).replace(source.sha256, abc)),
            zip("manifest.json", manifest(emptyList()).replace("\"positions\":[]", "\"positions\":[{}]")),
            zip("manifest.json", manifest(emptyList()).replace("\"comments\":[]", "\"comments\":[{}]")),
            zip("manifest.json", file),
            zip("manifest.json", file, "xyz"),
            zip("manifest.json", manifest(listOf(book.copy(size = 4))), "abc"),
        )) {
            responses += bad.toResponseBody(mime)
            val failure = runCatching { sync.archive(destination) }.exceptionOrNull()
            assertTrue("无效备份应在校验时失败，实际为 $failure", failure is LibraryIntegrityException)
            assertEquals("previous", destination.readText())
        }

        // 本人对共享书的进度和评论随备份保留，书主的原件不随之导出。
        val time = "2026-12-27T02:00:00Z"
        val position = """{"book_id":9,"revision":1,"locator":"{\"chapter\":0}","updated_at":"$time"}"""
        val comment = """{"book_id":9,"id":1,"user_id":12,"username":"甲","content":"好","created_at":"$time"}"""
        val complete = manifest(listOf(link, book), listOf(source.copy(revision = 2), source))
            .replace("\"positions\":[]", "\"positions\":[$position]")
            .replace("\"comments\":[]", "\"comments\":[$comment]")
        val good = zip("manifest.json", complete, "abc")
        responses += good.toResponseBody(mime)
        sync.archive(destination)
        assertTrue(good.contentEquals(destination.readBytes()))
    }
}
