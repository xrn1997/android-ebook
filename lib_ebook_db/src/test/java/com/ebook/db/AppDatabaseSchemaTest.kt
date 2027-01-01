package com.ebook.db

import android.content.Context
import android.content.ContextWrapper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import com.ebook.db.di.DatabaseModule
import com.ebook.db.entity.BookSourceEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 从 Room 的导出结构建库，由应用的数据库入口执行迁移并校验最终结构。 */
internal suspend fun TemporaryFolder.checkDatabase(
    version: Int,
    seed: SQLiteConnection.() -> Unit,
    verify: suspend (AppDatabase) -> Unit,
) {
    val dir = newFolder("v$version")
    val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String) = File(dir, File(name).name)
    }
    val path = "schemas/com.ebook.db.AppDatabase/$version.json"
    val file = File(path).takeIf { it.isFile } ?: File("lib_ebook_db", path)
    val schema = JSONObject(file.readText()).getJSONObject("database")
    assertEquals(path, version, schema.getInt("version"))
    BundledSQLiteDriver().open(context.getDatabasePath(AppDatabase.DATABASE_NAME).absolutePath).use { db ->
        val tables = schema.getJSONArray("entities")
        for (i in 0 until tables.length()) {
            val table = tables.getJSONObject(i)
            fun create(item: JSONObject) {
                db.execSQL(item.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            }
            create(table)
            table.optJSONArray("indices")?.let { indices ->
                for (j in 0 until indices.length()) create(indices.getJSONObject(j))
            }
        }
        db.seed()
        db.execSQL("PRAGMA user_version = $version")
    }
    val database = DatabaseModule.provideAppDatabase(context)
    try {
        verify(database)
    } finally {
        database.close()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppDatabaseSchemaTest {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun `历史原生书源升级后与新库的默认格式一致`() = runBlocking {
        val source = BookSourceEntity(url = "site", name = "原生", ruleJson = "{}", addedAt = 1L)
        for (version in listOf(5, AppDatabase.VERSION)) {
            root.checkDatabase(version, seed = {
                val imported = if (version == 5) ", is_user_imported" else ""
                val flag = if (version == 5) ", 1" else ""
                execSQL(
                    "INSERT INTO book_source(url,name,rule_json,enabled,weight,group_name,added_at$imported) " +
                        "VALUES ('site','原生','{}',1,0,'小说',1$flag)"
                )
            }) { db ->
                assertEquals("v$version", source, db.bookSourceDao().getByUrl(source.url))
            }
        }
    }
}
