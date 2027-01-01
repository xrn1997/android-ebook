package com.ebook.find.repository

import com.ebook.db.entity.LibraryEntity
import com.xrn1997.common.util.Logger
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 发现页文件缓存。URL 选文件，规则版本决定能否复用，过期策略归仓库。 */
class LibraryDiskCache(private val dir: File) {

    data class Entry(val data: LibraryEntity, val savedAtMillis: Long)

    /** 损坏文件按未命中处理。读、替换与清理互斥，避免误删刚替换的新文件。 */
    @Synchronized
    fun read(sourceUrl: String, ruleVersion: String = ""): Entry? {
        val file = fileFor(sourceUrl)
        return try {
            if (!file.isFile) return null
            val envelope = json.decodeFromString(LibraryCacheEnvelope.serializer(), file.readText())
            if (envelope.ruleVersion != ruleVersion) return null
            Entry(envelope.data.toLibrary(), envelope.savedAtMillis)
        } catch (e: Exception) {
            Logger.w(TAG, "书库缓存读取失败，按未命中处理（${e.javaClass.simpleName}）")
            deleteIfPresent(file)
            null
        }
    }

    @Synchronized
    fun write(
        sourceUrl: String,
        entity: LibraryEntity,
        savedAtMillis: Long = System.currentTimeMillis(),
        ruleVersion: String = "",
    ) {
        val target = fileFor(sourceUrl)
        try {
            dir.mkdirs()
            clearTemporaryFiles(target)
            val tmp = File.createTempFile("${target.name}.", ".tmp", dir)
            try {
                val envelope = LibraryCacheEnvelope(savedAtMillis, LibraryCacheData.fromLibrary(entity), ruleVersion)
                tmp.writeText(json.encodeToString(LibraryCacheEnvelope.serializer(), envelope))
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                deleteIfPresent(tmp)
            }
        } catch (e: Exception) {
            Logger.w(TAG, "书库缓存写入失败（${e.javaClass.simpleName}）")
        }
    }

    @Synchronized
    fun remove(sourceUrl: String) {
        val target = fileFor(sourceUrl)
        deleteIfPresent(target)
        clearTemporaryFiles(target)
    }

    /** 进程中止留下的半份写入，在同源下一次更新时清理。 */
    private fun clearTemporaryFiles(target: File) {
        dir.listFiles { _, name -> name.startsWith("${target.name}.") && name.endsWith(".tmp") }
            ?.forEach(::deleteIfPresent)
    }

    private fun deleteIfPresent(file: File) {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: Exception) {
            Logger.w(TAG, "书库缓存删除失败（${e.javaClass.simpleName}）")
        }
    }

    private fun fileFor(sourceUrl: String): File {
        // 保持历史文件名，书源改名不影响缓存。
        val key = "cache_library:$sourceUrl"
        val name = MessageDigest.getInstance("MD5").digest(key.toByteArray()).toHexString()
        return File(dir, "$name.json")
    }

    private companion object {
        private const val TAG = "LibraryDiskCache"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** 保存写入时间，清理或备份可能改变文件的修改时间。 */
@Serializable
private data class LibraryCacheEnvelope(
    val savedAtMillis: Long,
    val data: LibraryCacheData,
    val ruleVersion: String = "",
)
