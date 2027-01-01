package com.ebook.common.mapper

import com.ebook.api.entity.Comment
import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.User
import com.ebook.api.service.user.MissingPayloadException
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.UserSession

fun LoginDTO.toUserSession(): UserSession {
    val identity = user
    val access = token
    val refresh = refreshToken
    if (identity == null || identity.id <= 0 || access.isNullOrBlank() || refresh.isNullOrBlank()) {
        throw MissingPayloadException("登录响应缺少身份或凭据")
    }
    return UserSession(identity.id, identity.username, identity.nickname, identity.image, access, refresh)
}

fun Comment.toBookComment(): BookComment = BookComment(
    id = id,
    userId = user.id,
    username = user.nickname.ifEmpty { user.username },
    avatar = user.image,
    commentKey = commentKey,
    chapterName = chapterName,
    bookName = bookName,
    content = content,
    addTime = addTime
)

fun List<Comment>.toBookCommentList(): List<BookComment> = map { it.toBookComment() }

fun BookComment.toApiComment(): Comment = Comment(
    id = id,
    user = User(id = userId, username = username, nickname = username, image = avatar),
    commentKey = commentKey,
    chapterName = chapterName,
    bookName = bookName,
    content = content,
    addTime = addTime,
)
