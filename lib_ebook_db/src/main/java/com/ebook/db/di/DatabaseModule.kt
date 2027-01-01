package com.ebook.db.di

import android.content.Context
import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.ebook.db.AppDatabase
import com.ebook.db.dao.BookGroupDao
import com.ebook.db.dao.BookInfoDao
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.BookSourceDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.dao.SearchHistoryDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /** 保留现有任务，存量行按普通下载处理。 */
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "ALTER TABLE download_chapter ADD COLUMN force_refresh INTEGER NOT NULL DEFAULT 0"
            )
        }
    }

    /** 旧本地正文已丢失原始空白，需重新导入。网络缓存到 v4 再清理。 */
    private val MIGRATION_2_3 = object : Migration(2, 3) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `book_group` (" +
                    "`comment_key` TEXT NOT NULL, `note_url` TEXT NOT NULL, " +
                    "`is_primary` INTEGER NOT NULL, PRIMARY KEY(`comment_key`, `note_url`))"
            )
            connection.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_book_group_note_url` " +
                    "ON `book_group` (`note_url`)"
            )
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN book_format TEXT")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN text_charset TEXT")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN match_name TEXT")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN match_author TEXT")
            connection.execSQL("ALTER TABLE chapter_list RENAME COLUMN dur_chapter_url TO content_ref")
            connection.execSQL("DELETE FROM book_content WHERE tag = 'loc_book'")
            connection.execSQL("DELETE FROM chapter_list WHERE tag = 'loc_book'")
            connection.execSQL("DELETE FROM book_info WHERE tag = 'loc_book'")
            connection.execSQL("DELETE FROM book_shelf WHERE tag = 'loc_book'")
        }
    }

    /** 清除失效的网络缓存，后续按章下载到文件。 */
    private val MIGRATION_3_4 = object : Migration(3, 4) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DROP TABLE IF EXISTS book_content")
            connection.execSQL("ALTER TABLE chapter_list DROP COLUMN has_cache")
        }
    }

    /** 只建空表，保留旧书的 tag 供重新导入书源后恢复关联。列默认值与 Room 建表保持一致。 */
    private val MIGRATION_4_5 = object : Migration(4, 5) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `book_source` (
                    `url` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `rule_json` TEXT NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `weight` INTEGER NOT NULL,
                    `group_name` TEXT NOT NULL,
                    `is_user_imported` INTEGER NOT NULL,
                    `added_at` INTEGER NOT NULL,
                    PRIMARY KEY(`url`)
                )
                """.trimIndent()
            )
        }
    }

    /** v5 的书源均为原生格式，存量行与新库使用同一默认值。 */
    private val MIGRATION_5_6 = object : Migration(5, 6) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE book_source ADD COLUMN format TEXT NOT NULL DEFAULT 'native'")
        }
    }

    /** 先区分并删除内置源，再移除归属列。 */
    private val MIGRATION_6_7 = object : Migration(6, 7) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL("DELETE FROM book_source WHERE is_user_imported = 0")
            connection.execSQL("ALTER TABLE book_source DROP COLUMN is_user_imported")
        }
    }

    /** 新增按书暂停标记表。升级时表为空，已有任务继续下载（ADR-0036）。 */
    private val MIGRATION_7_8 = object : Migration(7, 8) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `paused_book` (`note_url` TEXT NOT NULL, PRIMARY KEY(`note_url`))"
            )
        }
    }

    /** 原件和章内位置均不能由旧页号推算，保留 null 直到有真实来源。 */
    private val MIGRATION_8_9 = object : Migration(8, 9) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN original_sha256 TEXT")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN progress_ref TEXT")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN progress_offset INTEGER")
            connection.execSQL("ALTER TABLE book_shelf ADD COLUMN progress_context TEXT")
        }
    }

    /** 书架条目区分同键重建，章节与下载的定位符只在书内唯一。下载表保留原有自增 id。 */
    private val MIGRATION_9_10 = object : Migration(9, 10) {
        override suspend fun migrate(connection: SQLiteConnection) = with(connection) {
            execSQL("ALTER TABLE book_shelf ADD COLUMN entry_id TEXT NOT NULL DEFAULT ''")
            execSQL("UPDATE book_shelf SET entry_id = lower(hex(randomblob(16)))")
            execSQL(
                """
                CREATE TABLE chapter_list_new (
                    note_url TEXT NOT NULL, dur_chapter_index INTEGER NOT NULL,
                    content_ref TEXT NOT NULL, dur_chapter_name TEXT NOT NULL, tag TEXT NOT NULL,
                    PRIMARY KEY(note_url, content_ref)
                )
                """.trimIndent()
            )
            execSQL(
                "INSERT INTO chapter_list_new " +
                    "SELECT note_url, dur_chapter_index, content_ref, dur_chapter_name, tag FROM chapter_list"
            )
            execSQL("DROP TABLE chapter_list")
            execSQL("ALTER TABLE chapter_list_new RENAME TO chapter_list")
            execSQL("CREATE INDEX idx_chapter_list_book_index ON chapter_list(note_url, dur_chapter_index)")
            execSQL("DROP INDEX idx_download_chapter_note_url")
            execSQL("DROP INDEX idx_download_chapter_dur_chapter_url")
            execSQL("CREATE INDEX idx_download_chapter_book_index ON download_chapter(note_url, dur_chapter_index)")
            execSQL("CREATE UNIQUE INDEX idx_download_chapter_book_url ON download_chapter(note_url, dur_chapter_url)")
            // 旧版移除书架条目时可能留下任务。同址重加后旧章不能交给新书下载。
            execSQL(
                """
                DELETE FROM download_chapter WHERE NOT EXISTS (
                    SELECT 1 FROM book_shelf s JOIN chapter_list c ON c.note_url = s.note_url
                    WHERE s.note_url = download_chapter.note_url AND s.tag = download_chapter.tag
                      AND s.tag != 'loc_book' AND c.content_ref = download_chapter.dur_chapter_url
                      AND c.dur_chapter_index = download_chapter.dur_chapter_index
                )
                """.trimIndent()
            )
            execSQL("DELETE FROM paused_book WHERE note_url NOT IN (SELECT note_url FROM download_chapter)")
        }
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context.applicationContext,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME
        ).addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
        ).setDriver(BundledSQLiteDriver()).build()
    }

    @Provides
    @Singleton
    fun provideBookShelfDao(db: AppDatabase): BookShelfDao = db.bookShelfDao()

    @Provides
    @Singleton
    fun provideBookInfoDao(db: AppDatabase): BookInfoDao = db.bookInfoDao()

    @Provides
    @Singleton
    fun provideChapterListDao(db: AppDatabase): ChapterListDao = db.chapterListDao()

    @Provides
    @Singleton
    fun provideSearchHistoryDao(db: AppDatabase): SearchHistoryDao = db.searchHistoryDao()

    @Provides
    @Singleton
    fun provideDownloadChapterDao(db: AppDatabase): DownloadChapterDao = db.downloadChapterDao()

    @Provides
    @Singleton
    fun provideBookGroupDao(db: AppDatabase): BookGroupDao = db.bookGroupDao()

    /** 书源表访问器：由 `lib_book_common` 的书源四面（实现为 `BookSourceManagerImpl`）消费，业务模块不直调（见 ADR-0016） */
    @Provides
    @Singleton
    fun provideBookSourceDao(db: AppDatabase): BookSourceDao = db.bookSourceDao()
}
