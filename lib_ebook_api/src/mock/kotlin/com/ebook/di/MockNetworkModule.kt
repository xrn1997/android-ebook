package com.ebook.di

import com.ebook.api.library.MockLibrarySync
import com.ebook.api.library.LibraryCatalog
import com.ebook.api.library.LibraryDocuments
import com.ebook.api.library.LibraryExport
import com.ebook.api.library.LibraryKeys
import com.ebook.api.library.LibraryProgress
import com.ebook.api.library.LibraryRevisions
import com.ebook.api.library.LibrarySharing
import com.ebook.api.service.user.AccountPassword
import com.ebook.api.service.user.AccountProfile
import com.ebook.api.service.user.AccountSignIn
import com.ebook.api.service.user.SessionRefresh
import com.ebook.api.service.user.MockUserNetwork
import com.ebook.api.service.comment.CommentDataSource
import com.ebook.api.service.comment.MockCommentNetwork
import com.ebook.api.service.release.ReleaseDataSource
import com.ebook.api.service.release.MockReleaseNetwork
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface MockNetworkModule {
    @Binds
    fun bindSignIn(impl: MockUserNetwork): AccountSignIn

    @Binds
    fun bindPassword(impl: MockUserNetwork): AccountPassword

    @Binds
    fun bindProfile(impl: MockUserNetwork): AccountProfile

    @Binds
    fun bindSessionRefresh(impl: MockUserNetwork): SessionRefresh

    @Binds
    fun bindComment(impl: MockCommentNetwork): CommentDataSource

    @Binds
    fun bindLibraryRevisions(impl: MockLibrarySync): LibraryRevisions

    @Binds
    fun bindLibraryCatalog(impl: MockLibrarySync): LibraryCatalog

    @Binds
    fun bindLibraryDocuments(impl: MockLibrarySync): LibraryDocuments

    @Binds
    fun bindLibraryProgress(impl: MockLibrarySync): LibraryProgress

    @Binds
    fun bindLibrarySharing(impl: MockLibrarySync): LibrarySharing

    @Binds
    fun bindLibraryKeys(impl: MockLibrarySync): LibraryKeys

    @Binds
    fun bindLibraryExport(impl: MockLibrarySync): LibraryExport

    @Binds
    fun bindRelease(impl: MockReleaseNetwork): ReleaseDataSource
}
