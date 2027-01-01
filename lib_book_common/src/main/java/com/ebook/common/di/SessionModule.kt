package com.ebook.common.di

import com.ebook.api.auth.TokenRefresher
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.ProfileEditor
import com.ebook.common.domain.SessionExpiry
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SessionTokenRefresher
import com.ebook.common.domain.UserSessionManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SessionModule {

    @Binds
    abstract fun bindSessionReader(impl: AndroidUserSessionManager): SessionReader

    @Binds
    abstract fun bindProfileEditor(impl: AndroidUserSessionManager): ProfileEditor

    @Binds
    abstract fun bindSessionExpiry(impl: AndroidUserSessionManager): SessionExpiry

    @Binds
    abstract fun bindUserSessionManager(
        impl: AndroidUserSessionManager
    ): UserSessionManager

    @Binds
    abstract fun bindTokenRefresher(
        impl: SessionTokenRefresher
    ): TokenRefresher
}
