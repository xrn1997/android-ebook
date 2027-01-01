package com.ebook.api.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class RefreshTokenRequest(
    @SerialName("refresh_token")
    val refreshToken: String,
    @SerialName("recovery_challenge")
    val recoveryChallenge: String? = null,
    @SerialName("recovery_verifier")
    val recoveryVerifier: String? = null,
)
