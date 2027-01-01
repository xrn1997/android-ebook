package com.ebook.find.di

import android.content.Context
import com.ebook.find.repository.LibraryDiskCache
import com.xrn1997.common.util.Logger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LibraryCacheModule {

    @Provides
    @Singleton
    fun provideLibraryDiskCache(@ApplicationContext context: Context): LibraryDiskCache {
        // 旧版缓存存放在偏好设置里，清理失败不影响书城使用。
        try {
            context.deleteSharedPreferences("ACache")
        } catch (e: Exception) {
            Logger.w("LibraryCacheModule", "清理旧书库缓存失败", e)
        }
        return LibraryDiskCache(File(context.cacheDir, "library_cache"))
    }
}
