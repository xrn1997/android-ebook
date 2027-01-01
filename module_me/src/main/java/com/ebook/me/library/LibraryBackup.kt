package com.ebook.me.library

import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 在 IO 线程执行。下载和完整性校验由 LibraryExport.archive 完成，成功后才允许截断目标文档。
 * 每次导出独占一份私有副本，写入失败、任务取消也要清理。
 */
internal suspend fun writeLibraryArchive(
    cache: File,
    archive: suspend (File) -> Unit,
    openDestination: () -> OutputStream?,
) {
    val file = withContext(Dispatchers.IO) {
        File.createTempFile("library-backup-", ".zip", cache)
    }
    try {
        archive(file)
        currentCoroutineContext().ensureActive()
        file.inputStream().use { input ->
            val output = openDestination() ?: throw IOException()
            output.use {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    output.write(buffer, 0, size)
                }
            }
        }
    } finally {
        file.delete()
    }
}
