package com.ebook.book.reader

import com.ebook.common.repository.BookAlreadyOnShelfException
import com.ebook.source.analyze.BookSourceNotFoundException

enum class SwitchFailureHint {
    SourceInvalid,
    AlreadyOnShelf,
    Generic,
    SearchFailed,
}

internal fun switchFailureHintOf(e: Throwable): SwitchFailureHint = when (e) {
    is BookSourceNotFoundException -> SwitchFailureHint.SourceInvalid
    is BookAlreadyOnShelfException -> SwitchFailureHint.AlreadyOnShelf
    else -> SwitchFailureHint.Generic
}
