package com.ebook.me.repository

import com.ebook.common.util.treeSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 缓存分类：缓存管理页按类展示与单独清理。
 *
 * 分类依据 cacheDir 内的实际产物（目录名以图片库默认磁盘缓存位置为准）：
 * - IMAGE：Coil（image_cache），另含老版本遗留的 Glide 目录，书籍封面/头像，可安全重下载
 * - TEMP：cacheDir 根目录的松散文件，如头像裁剪产物（cropped_*.jpg）
 * - OTHER：除图片缓存外的其余子目录
 */
enum class CacheType { IMAGE, TEMP, OTHER }

/**
 * 各分类缓存占用（字节）。
 *
 * 三档由同一次遍历分档累加得出，[totalBytes] 恒等于三者之和（不再有差值与负数可言）。
 */
data class CacheBreakdown(
    val imageBytes: Long,
    val tempBytes: Long,
    val otherBytes: Long,
) {
    val totalBytes: Long get() = imageBytes + tempBytes + otherBytes
}

/**
 * 缓存明细条目：分类 BottomSheet 内展示的单个文件/目录。
 *
 * IMAGE/OTHER 以目录为粒度（图片缓存内部文件名为 hash，对用户无意义），
 * TEMP 以文件为粒度（文件名有业务含义，如 cropped_xxx.jpg 头像裁剪产物）。
 */
data class CacheEntry(
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
)

/** 只管理 cacheDir 的子项，书籍原件与章文件由 BookStore 负责。 */
class CacheModel(private val cacheRoot: File) {
    suspend fun cacheSizeBytes(): Long = withContext(Dispatchers.IO) { cacheRoot.treeSize() }

    /** 某一项删除失败仍继续处理其余项。已不存在的目录视为清空。 */
    suspend fun clear(type: CacheType? = null): Boolean = withContext(Dispatchers.IO) {
        val entries = cacheRoot.listFiles() ?: return@withContext !cacheRoot.exists()
        var complete = true
        for (entry in entries) {
            if (type != null && entry.category() != type) continue
            if (!entry.deleteRecursively() && entry.exists()) complete = false
        }
        complete
    }

    suspend fun cacheBreakdown(): CacheBreakdown = withContext(Dispatchers.IO) {
        var image = 0L
        var temp = 0L
        var other = 0L
        for (entry in cacheRoot.listFiles().orEmpty()) {
            when (entry.category()) {
                CacheType.IMAGE -> image += entry.treeSize()
                CacheType.TEMP -> temp += entry.length()
                CacheType.OTHER -> other += entry.treeSize()
            }
        }
        CacheBreakdown(image, temp, other)
    }

    suspend fun cacheEntries(type: CacheType): List<CacheEntry> = withContext(Dispatchers.IO) {
        cacheRoot.listFiles().orEmpty().filter { it.category() == type }.map {
            val directory = it.isDirectory
            CacheEntry(it.name, if (directory) it.treeSize() else it.length(), directory)
        }.sortedByDescending { it.sizeBytes }
    }

    private fun File.category() = when {
        isFile -> CacheType.TEMP
        name == "image_cache" || name == "image_manager_disk_cache" -> CacheType.IMAGE
        else -> CacheType.OTHER
    }
}
