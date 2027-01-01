package com.ebook.book

internal const val MAX_COMMENT_LENGTH = 1_000

internal fun String.validComment(): Boolean =
    isNotBlank() && codePointCount(0, length) <= MAX_COMMENT_LENGTH
