package com.ebook.source.script

import com.ebook.api.service.source.SourceResponseTooLargeException
import com.ebook.source.sandbox.SourceNetworkExit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OkHttpScriptTransportTest {
    private val request = ScriptRequest("https://fixture.invalid/book", retry = 2)

    @Test
    fun `传输拒绝越界预算且不发出请求`() = runBlocking {
        val calls = AtomicInteger()
        val base = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(ByteArray(0).toResponseBody()).build()
        }.build()
        val transport = OkHttpScriptTransport(SourceNetworkExit.contentClientFor(base))
        for (invalid in listOf(request.copy(retry = Int.MAX_VALUE), request.copy(timeoutMs = Long.MAX_VALUE))) {
            val failure = runCatching { transport.execute(invalid) }.exceptionOrNull()
            assertTrue(failure is RuleSyntaxException)
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun `未知长度响应超限后停止读取并关闭且不重试`() = runBlocking {
        val bytes = Buffer().writeUtf8("123456789abcdef")
        var closed = false
        var calls = 0
        val base = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val source = object : ForwardingSource(bytes) {
                override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(3L, byteCount))
                override fun close() {
                    closed = true
                    super.close()
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(source.buffer().asResponseBody()).build()
        }.build()
        val transport = OkHttpScriptTransport(SourceNetworkExit.contentClientFor(base))
        val failure = runCatching { transport.execute(request.copy(limitBytes = 8)) }.exceptionOrNull()
        assertTrue(failure is SourceResponseTooLargeException)
        assertTrue(closed && bytes.size in 1..6)
        assertEquals(1, calls)
    }

    @Test(timeout = 10_000)
    fun `取消在途请求会中止底层调用且不再重试`() = runBlocking {
        val started = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val idle = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val base = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            started.complete(chain.call())
            check(release.await(5, TimeUnit.SECONDS))
            throw IOException("offline")
        }.build()
        base.dispatcher.idleCallback = Runnable { idle.complete(Unit) }
        val transport = OkHttpScriptTransport(SourceNetworkExit.contentClientFor(base))
        val job = launch { transport.execute(request) }
        try {
            val call = started.await()
            job.cancel()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
        job.join()
        idle.await()
        assertEquals(1, calls.get())
    }

    @Test
    fun `网络故障与非成功状态可重试且成功响应按书源字符集解码`() = runBlocking {
        val gbk = charset("GBK")
        var calls = 0
        val base = OkHttpClient.Builder().addInterceptor { chain ->
            if (++calls == 1) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (calls == 2) 503 else 200).message("fixture")
                .body("正文".toByteArray(gbk).toResponseBody()).build()
        }.build()
        val transport = OkHttpScriptTransport(SourceNetworkExit.contentClientFor(base))
        assertEquals("正文", transport.execute(request.copy(charset = gbk.name())))
        assertEquals(3, calls)
    }
}
