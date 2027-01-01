package com.ebook.book.importer

import android.content.Context
import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.EpubSourceReader
import com.ebook.common.analyze.local.SourceReader
import com.ebook.common.analyze.local.TxtSourceReader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ImporterModule {
    @Provides
    @Singleton
    @ImportScratch
    fun provideImportScratchDir(@ApplicationContext context: Context): File =
        File(context.cacheDir, "import")

    @Provides
    @Singleton
    fun provideSourceReaders(
        txt: TxtSourceReader,
        epub: EpubSourceReader,
    ): Map<BookFormat, SourceReader> =
        mapOf(
            BookFormat.TXT to txt,
            BookFormat.EPUB to epub,
        )
}
