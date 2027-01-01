package com.ebook.find.view

import android.content.Context
import com.ebook.find.R
import com.ebook.find.mvvm.viewmodel.FindNotice

internal fun findNoticeText(context: Context, notice: FindNotice): String = context.getString(
    when (notice) {
        is FindNotice.SourceInvalid -> R.string.book_source_invalid
        is FindNotice.AddBookFailed -> R.string.add_to_shelf_failed
    }
)
