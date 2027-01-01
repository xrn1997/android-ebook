package com.ebook.db.entity

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** 搜索和书城共用的书籍预览。tag 是书源地址，origin 是显示名。 */
@Parcelize
data class SearchBookEntity(
    var noteUrl: String = "",
    var coverUrl: String = "",
    var name: String = "",
    var author: String = "",
    var words: Long = 0,
    var state: String = "",
    var lastChapter: String = "",
    var tag: String = "",
    var kind: String = "",
    var origin: String = "",
    var desc: String = "",
) : Parcelable
