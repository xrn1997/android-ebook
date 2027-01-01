package com.ebook.api.library

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/** 服务端回执、清单或内容不一致，禁止继续导入。 */
class LibraryIntegrityException(cause: Throwable? = null) : IOException(cause)

/** 版本比对以原始 JSON 的 UTF-8 字节为准，不重排字段或折叠空白。 */
fun String.ruleDigest(): String = encodeUtf8().sha256().hex()

internal fun LibrarySource.checkRule(requestedId: Long, requestedRevision: Long?): LibrarySource {
    if (id != requestedId || revision <= 0 || (requestedRevision != null && revision != requestedRevision)) {
        throw LibraryIntegrityException()
    }
    val rule = ruleJson ?: throw LibraryIntegrityException()
    if (rule.toByteArray().size > LIBRARY_MAX_RULE_BYTES || rule.ruleDigest() != sha256) {
        throw LibraryIntegrityException()
    }
    return this
}

/** 文件上传和导出共用的 MIME 类型。网络书无可导出的原文件。 */
fun fileMime(format: String): String = when (format) {
    "txt" -> "text/plain"
    "epub" -> "application/epub+zip"
    "pdf" -> "application/pdf"
    else -> throw IllegalArgumentException("Unsupported library file format")
}

/**
 * 目标同目录临时文件，校验后一次替换。断网、校验失败或取消时保留旧文件。
 * [transfer] 返回边写边算出的摘要，避免为校验再读一次大文件。
 */
internal suspend fun LibraryBook.downloadVerified(
    destination: File,
    transfer: suspend (File) -> String,
) = destination.replaceVerified { temp ->
    fileMime(format)
    if (size !in 1..LIBRARY_MAX_FILE_BYTES) throw LibraryIntegrityException()
    val digest = transfer(temp)
    if (temp.length() != size || digest != sha256) throw LibraryIntegrityException()
}

internal suspend fun File.replaceVerified(prepare: suspend (File) -> Unit) = withContext(Dispatchers.IO) {
    val temp = File.createTempFile("ebook-", ".part", absoluteFile.parentFile)
    try {
        prepare(temp)
        currentCoroutineContext().ensureActive()
        Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Unit
    } finally {
        temp.delete()
    }
}

/** 最多多读一个字节，用于区分刚好读完和服务端实际超长。 */
internal suspend fun InputStream.copyAndHash(destination: File, limit: Long): String {
    val digest = MessageDigest.getInstance("SHA-256")
    destination.outputStream().use { output ->
        DigestInputStream(this, digest).copyCancellable(output, limit + 1)
    }
    return digest.digest().toByteString().hex()
}

/** 备份可以包含多个大文件，流式复制，不套单本大小上限。 */
internal suspend fun InputStream.copyCancellable(output: OutputStream, limit: Long = Long.MAX_VALUE) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = limit
    while (remaining > 0) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        if (count == -1) break
        output.write(buffer, 0, count)
        remaining -= count
    }
}
