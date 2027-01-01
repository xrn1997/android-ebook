package com.ebook.find.mvvm.viewmodel

import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.http.ResponseException

sealed interface FindNotice {
    val cause: Throwable
    data class SourceInvalid(override val cause: Throwable) : FindNotice
    data class AddBookFailed(override val cause: Throwable) : FindNotice
}

internal fun findNoticeOf(e: ResponseException): FindNotice =
    when (val cause = e.cause) {
        is BookSourceNotFoundException -> FindNotice.SourceInvalid(cause)
        else -> FindNotice.AddBookFailed(e)
    }
