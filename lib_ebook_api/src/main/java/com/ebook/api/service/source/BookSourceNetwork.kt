package com.ebook.api.service.source

import com.ebook.api.entity.BookSourceRule
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Response

private val defaultHeaders = headersOf(
    "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8",
    "Cache-Control", "no-cache",
    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
)

class BookSourceNetwork(
    private val rule: BookSourceRule,
    private val okHttpClient: OkHttpClient,
) : BookSourceDataSource {

    /** 请求和页面内相对链接共用同一个基准地址。 */
    fun absoluteUrl(url: String): String {
        val root = rule.url.trimEnd('/')
        return when {
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> url
            // 源根没有 scheme 时按网页惯例回落 https（与 join 的协议相对分支同口径）
            url.startsWith("//") -> "${root.substringBefore("://", "").ifEmpty { "https" }}:$url"
            else -> "$root/${url.trimStart('/')}"
        }
    }

    override suspend fun getPage(url: String, method: String, body: String): String =
        fetch(url, method, body, MAX_SOURCE_PAGE_BYTES)

    suspend fun getTocPage(url: String): String = fetch(url, "", "", MAX_SOURCE_TOC_BYTES)

    private suspend fun fetch(url: String, method: String, body: String, limitBytes: Int): String {
        val requestMethod = method.ifEmpty { rule.method }
        val requestBody = body.ifEmpty { rule.body }
        val request = Request.Builder().url(absoluteUrl(url)).headers(defaultHeaders)
        rule.headers.forEach { (name, value) -> request.header(name, value) }
        if (requestMethod.equals("POST", ignoreCase = true) && requestBody.isNotEmpty()) {
            val type = rule.headers.entries.lastOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                ?: "application/x-www-form-urlencoded; charset=${rule.charset}"
            request.post(requestBody.toByteArray(charset(rule.charset)).toRequestBody(type.toMediaType()))
        }
        return okHttpClient.newCall(request.build()).readResponse { response ->
            if (!response.isSuccessful) throw HttpException(Response.error<Unit>(response.body, response))
            // EncodingInterceptor 会改写 Content-Type，原始字节只按规则解码一次。
            String(response.body.readSourceBytes(limitBytes), charset(rule.charset))
        }
    }
}
