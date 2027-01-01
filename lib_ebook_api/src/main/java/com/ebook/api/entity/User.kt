package com.ebook.api.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class User(
    @SerialName("uid") val id: Long = 0L,
    val username: String = "",
    @SerialName("avatar") val image: String = "",
    val nickname: String = "",
    val email: String = "",
)
