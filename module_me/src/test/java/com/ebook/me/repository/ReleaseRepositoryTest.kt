package com.ebook.me.repository

import com.ebook.api.entity.ReleaseAsset
import com.ebook.api.entity.ReleaseResponse
import com.ebook.api.service.release.ReleaseDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.URI

class ReleaseRepositoryTest {
    private class Source(private val reply: (String) -> ReleaseResponse) : ReleaseDataSource {
        val hosts = mutableListOf<String>()

        override suspend fun getLatest(endpoint: String): ReleaseResponse {
            val host = URI(endpoint).host
            hosts += host
            return reply(host)
        }
    }

    @Test
    fun `主源成功时只展示第一个可安全打开的安装包`() = runBlocking {
        val url = "https://download.example/app.apk"
        val source = Source {
            ReleaseResponse(tagName = "V1.3.0", assets = listOf(
                ReleaseAsset("src.zip", "https://download.example/src.zip"),
                ReleaseAsset("missing.apk"),
                ReleaseAsset("legacy.apk", "http://download.example/app.apk"),
                ReleaseAsset("other.apk", "intent://example"),
                ReleaseAsset("app.APK", url),
            ))
        }
        val result = ReleaseRepository(source).checkLatestRelease()
        assertEquals(listOf("api.github.com"), source.hosts)
        assertEquals(url, result?.apkDownloadUrl)
    }

    @Test
    fun `主源不可用才切换到备用源，没有安全附件仍展示版本`() = runBlocking {
        val failures = listOf<() -> ReleaseResponse>(
            { throw IOException("连接失败") },
            { throw SerializationException("格式错误") },
            { ReleaseResponse(tagName = " ") },
            { ReleaseResponse(tagName = "nightly") },
            { ReleaseResponse(tagName = "v1.2.99999999999") },
        )
        for (fail in failures) {
            val source = Source { host ->
                if (host == "api.github.com") fail()
                else ReleaseResponse("V1.3.1", assets = listOf(ReleaseAsset("a.apk", "http://other/a.apk")))
            }
            val result = ReleaseRepository(source).checkLatestRelease()
            assertEquals(listOf("api.github.com", "api.gitcode.com"), source.hosts)
            assertEquals(ReleaseCheckResult("V1.3.1", "", null), result)
        }
    }

    @Test
    fun `全部源失败时不返回版本`() = runBlocking {
        val source = Source { throw IOException("连接失败") }
        assertNull(ReleaseRepository(source).checkLatestRelease())
        assertEquals(listOf("api.github.com", "api.gitcode.com"), source.hosts)
    }

    @Test
    fun `页面取消时停止检查且不请求备用源`() {
        val source = Source { throw CancellationException("页面关闭") }
        val error = assertThrows(CancellationException::class.java) {
            runBlocking { ReleaseRepository(source).checkLatestRelease() }
        }
        assertEquals("页面关闭", error.message)
        assertEquals(listOf("api.github.com"), source.hosts)
    }
}
