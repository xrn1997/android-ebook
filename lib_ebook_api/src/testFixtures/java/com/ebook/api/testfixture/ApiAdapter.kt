package com.ebook.api.testfixture

import com.ebook.api.auth.SessionVersion
import com.ebook.api.auth.TokenRefresher
import com.ebook.api.utils.CoroutineAdapter

fun apiAdapter(
    session: SessionVersion = SessionVersion(),
    onRefresh: () -> Boolean = { false },
) = CoroutineAdapter(object : TokenRefresher {
    override val version = session
    override suspend fun refresh(expired: SessionVersion, supportsRecovery: Boolean) = onRefresh()
})
