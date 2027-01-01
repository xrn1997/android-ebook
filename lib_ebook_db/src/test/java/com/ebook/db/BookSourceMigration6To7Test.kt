package com.ebook.db

import androidx.sqlite.execSQL
import com.ebook.db.entity.BookSourceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookSourceMigration6To7Test {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun `移除内置源后保留用户导入的脚本及其设置`() = runBlocking {
        root.checkDatabase(6, seed = {
            execSQL(
                """
                INSERT INTO book_source(url,name,rule_json,enabled,weight,group_name,is_user_imported,format,added_at)
                VALUES ('builtin','内置','{}',1,0,'小说',0,'native',1),
                       ('user','导入','script rules',0,2,'漫画',1,'script',3)
                """.trimIndent()
            )
        }) { db ->
            val expected = BookSourceEntity(
                url = "user", name = "导入", ruleJson = "script rules", enabled = false,
                weight = 2, group = "漫画", format = "script", addedAt = 3L,
            )
            assertEquals(listOf(expected), db.bookSourceDao().getAll())
        }
    }
}
