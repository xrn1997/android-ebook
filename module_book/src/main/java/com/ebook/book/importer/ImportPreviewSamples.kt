package com.ebook.book.importer

import com.ebook.common.domain.ParsedBookMeta
import com.ebook.common.ui.preview.SAMPLE_SOURCE_URL
import com.ebook.db.entity.ImportMatch
import java.io.File

internal const val SAMPLE_LOCAL_STORAGE_ROOT = "/storage/emulated/0"

internal fun sampleLocalBookFiles(): List<File> =
    listOf("山海拾遗.txt", "长安小吏.txt", "星轨编年史.txt").map {
        File("$SAMPLE_LOCAL_STORAGE_ROOT/download/$it")
    }

internal fun sampleImportDuplicate(hasLocalMatch: Boolean = true): ImportDuplicateState.Detected {
    val meta = ParsedBookMeta("山海拾遗", "佚名")
    val matches = buildList {
        if (hasLocalMatch) add(ImportMatch("local", meta.title, meta.author, true, "local-id"))
        add(ImportMatch("$SAMPLE_SOURCE_URL/book/1", meta.title, meta.author, false, "remote-id"))
    }
    return ImportDuplicateState.Detected(meta, matches)
}
