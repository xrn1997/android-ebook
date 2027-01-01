package com.ebook.api.service.source

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.intercepter.EncodingInterceptor
import com.ebook.api.utils.NetworkModule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import retrofit2.HttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BookSourceNetworkTest {

    private val sent = mutableListOf<Call>()

    private fun clientReturning(body: ByteArray): OkHttpClient =
        clientReturning(body.toResponseBody("text/html".toMediaTypeOrNull()))

    private fun clientReturning(body: ResponseBody, code: Int = 200): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(EncodingInterceptor("UTF-8"))
            .addInterceptor { chain ->
                sent += chain.call()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

    @Test(timeout = 10_000)
    fun `收到响应头后取消取文会中断仍在读取的请求`() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val stream = object : ForwardingSource(Buffer()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reading.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                return -1
            }
        }
        val rule = BookSourceRule(url = "https://fixture.invalid/")
        val network = BookSourceNetwork(rule, clientReturning(stream.buffer().asResponseBody()))
        val job = launch(Dispatchers.IO) { network.getPage("chapter") }
        try {
            reading.await()
            job.cancel()
            assertTrue(sent.single().isCanceled())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `页面中的跨站绝对链接不继承源站的自定义头和默认表单`() = runTest {
        val rule = BookSourceRule(
            url = "https://source.example/",
            headers = mapOf("Cookie" to "fixture", "X-Source" to "site"),
            method = "POST", body = "site=fixture",
        )
        val network = BookSourceNetwork(rule, clientReturning("ok".toByteArray()))
        network.getPage("https://other.example/chapter")
        val request = sent.single().request()
        assertEquals("GET", request.method)
        assertEquals(null, request.header("Cookie"))
        assertEquals(null, request.header("X-Source"))
    }

    @Test
    fun `同源跳转保留书源自定义头，跨端口跳转只发送匿名请求`() = runTest {
        MockWebServer().use { origin ->
            MockWebServer().use { other ->
                origin.start()
                other.start()
                fun redirect(to: String) = MockResponse.Builder().code(302).addHeader("Location", to).build()
                origin.enqueue(redirect("/next"))
                origin.enqueue(redirect(other.url("/final").toString()))
                other.enqueue(MockResponse(body = "ok"))
                val headers = mapOf("X-Source" to "site", "Cookie" to "session=fixture")
                val rule = BookSourceRule(url = origin.url("/").toString(), headers = headers)
                val network = BookSourceNetwork(rule, NetworkModule.provideSourceOkHttpClient())

                assertEquals("ok", network.getPage("start"))
                val initial = origin.takeRequest()
                val next = origin.takeRequest()
                val final = other.takeRequest()
                for ((name, value) in headers) {
                    assertEquals(value, initial.headers[name])
                    assertEquals(value, next.headers[name])
                    assertEquals(null, final.headers[name])
                }
            }
        }
    }

    @Test
    fun `目录可容纳超过普通页面上限的响应`() = runTest {
        val rule = BookSourceRule(url = "https://fixture.invalid/")
        val content = ByteArray(MAX_SOURCE_PAGE_BYTES + 1)
        val network = BookSourceNetwork(rule, clientReturning(content))
        val failure = runCatching { network.getPage("book") }.exceptionOrNull()
        assertTrue(failure is SourceResponseTooLargeException)
        assertEquals(1, sent.size)
        val toc = BookSourceNetwork(rule, clientReturning(content)).getTocPage("toc")
        assertEquals(content.size, toc.length)
    }

    @Test
    fun `错误响应保留状态码并在缓冲错误体前关闭`() = runTest {
        val bytes = Buffer().writeUtf8("unneeded")
        var closed = false
        val source = object : ForwardingSource(bytes) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        val client = clientReturning(source.buffer().asResponseBody(), code = 503)
        val rule = BookSourceRule(url = "https://fixture.invalid/")
        val failure = runCatching { BookSourceNetwork(rule, client).getPage("book") }.exceptionOrNull()
        assertTrue(failure is HttpException && failure.code() == 503)
        assertTrue(closed)
        assertEquals("unneeded", bytes.readUtf8())
    }

    @Test
    fun `非 UTF-8 书源按 rule charset 显式字节解码`() = runTest {
        val expected = "第一章 中文正文"
        val rule = BookSourceRule(url = "https://gbk.example/", charset = "gbk")
        val network = BookSourceNetwork(rule, clientReturning(expected.toByteArray(Charset.forName("GBK"))))

        val actual = network.getPage("https://gbk.example/book/1")

        assertEquals("GBK 原始字节必须在第一次解码时就按 rule.charset 解，不能先走 UTF-8", expected, actual)
    }

    @Test
    fun `POST 请求和响应都使用书源字符集并保留自定义请求头`() = runTest {
        val expected = "搜索结果 中文正文"
        val rule = BookSourceRule(
            url = "https://gbk.example/",
            charset = "gbk",
            method = "POST",
            headers = mapOf("User-Agent" to "reader"),
            body = "q=中文",
        )
        val network = BookSourceNetwork(rule, clientReturning(expected.toByteArray(Charset.forName("GBK"))))

        val actual = network.getPage("https://gbk.example/search")

        assertEquals("POST 分支也必须拿原始字节按 rule.charset 解", expected, actual)
        val request = sent.single().request()
        assertEquals("POST", request.method)
        assertEquals("reader", request.header("User-Agent"))
        val body = requireNotNull(request.body) { "POST 请求必须带上规则里配的请求体" }
        val gbk = Charset.forName("GBK")
        assertEquals(gbk, body.contentType()?.charset())
        assertEquals(rule.body, Buffer().also(body::writeTo).readString(gbk))
    }

    @Test
    fun `源根带路径且无尾斜杠时相对链接仍保留路径`() = runTest {
        val html = "<html>ok</html>"
        val rule = BookSourceRule(url = "https://path.example/books", charset = "utf-8")
        val network = BookSourceNetwork(rule, clientReturning(html.toByteArray()))

        network.getPage("1")
        assertEquals("https://path.example/books/1", sent.single().request().url.toString())
    }

    /**
     * [BookSourceNetwork.absoluteUrl] 是「相对链接写在哪页」的基准，必须与 `getPage`
     * 真正发出的地址同源：这里同时锁相对拼源根、绝对原样，以及两者落到同一个请求上。
     */
    @Test
    fun `absoluteUrl 与 getPage 发出的地址同源`() = runTest {
        val html = "<html>ok</html>"
        val rule = BookSourceRule(url = "https://root.example/books/", charset = "utf-8")
        val network = BookSourceNetwork(rule, clientReturning(html.toByteArray()))

        assertEquals("绝对地址原样", "https://other.example/x", network.absoluteUrl("https://other.example/x"))
        assertEquals(
            "相对地址按书源根拼接（尾斜杠不重复）",
            "https://root.example/books/list/1",
            network.absoluteUrl("/list/1"),
        )

        network.getPage("https://root.example/books/list/1")

        assertEquals("解析基准与实际请求必须是同一个地址", "https://root.example/books/list/1", sent.single().request().url.toString())
    }

    /**
     * 形态判据要与 `TocPageUrl.join` 的前三条对齐（规格 §6.5）：旧的 `startsWith("http")` 松判据
     * 把 `httpfoo/x` 这种路径当绝对地址原样送出，而协议相对 `//host/x` 会被拼进源根路径得到
     * `https://root.example/books//cdn.example/x`——两条都不报错，只是请求打到不相干的地址。
     */
    @Test
    fun `absoluteUrl 认协议不认前缀且协议相对取源根 scheme`() {
        val rule = BookSourceRule(url = "https://root.example/books/", charset = "utf-8")
        val network = BookSourceNetwork(rule, clientReturning("<html>ok</html>".toByteArray()))

        assertEquals("大写 scheme 也是绝对地址", "HTTP://other.example/x", network.absoluteUrl("HTTP://other.example/x"))
        assertEquals(
            "以 http 开头的路径不是协议，按源根拼接",
            "https://root.example/books/httpfoo/x",
            network.absoluteUrl("httpfoo/x"),
        )
        assertEquals(
            "协议相对只换 scheme，不进源根路径",
            "https://cdn.example/x",
            network.absoluteUrl("//cdn.example/x"),
        )
    }
}
