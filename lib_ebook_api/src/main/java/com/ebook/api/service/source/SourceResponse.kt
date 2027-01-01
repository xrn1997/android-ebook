package com.ebook.api.service.source

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException

/** 目录可能整本列出，给它单独的单页预算。脚本回调另受 Binder 帧上限约束。 */
const val MAX_SOURCE_PAGE_BYTES = 4 * 1024 * 1024
const val MAX_SOURCE_TOC_BYTES = 8 * 1024 * 1024

class SourceResponseTooLargeException(val limitBytes: Int) :
    IOException("书源响应超过 $limitBytes 字节上限")

/** 在 OkHttp 回调内读完并关闭响应。取消覆盖排队、请求和读流，迟到的响应不会交给调用方。 */
suspend fun <T> Call.readResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        continuation.context.ensureActive()
                        read(it)
                    }
                })
            }
        })
    }

/** 按 OkHttp 解压后的流判上限。多探一个字节以区分刚好装满和仍有后续数据。 */
fun ResponseBody.readSourceBytes(limitBytes: Int): ByteArray {
    if (contentLength() > limitBytes) throw SourceResponseTooLargeException(limitBytes)
    val stream = source()
    if (stream.request(limitBytes.toLong() + 1)) {
        throw SourceResponseTooLargeException(limitBytes)
    }
    return stream.buffer.readByteArray()
}
