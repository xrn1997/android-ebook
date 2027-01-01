package com.ebook.book.importer

import android.app.Application
import android.net.Uri
import com.ebook.db.entity.BookShelfEntity
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 外部打开只核对是否为同一原件。扫描导入和书库恢复的作品判重见 [LocalImportCoordinator]。 */
@Singleton
class BookImportRepository @Inject constructor(
    private val application: Application,
    private val importer: LocalBookImporter,
) {
    suspend fun import(uri: Uri): BookShelfEntity = withContext(Dispatchers.IO) {
        val resolver = application.contentResolver
        importer.import(resolver.documentName(uri)) {
            resolver.openInputStream(uri) ?: throw IOException("无法读取书籍")
        }.bookShelf
    }
}
