package com.ebook.api.service.release

import com.ebook.api.entity.ReleaseResponse
import com.ebook.api.utils.MockAssets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class MockReleaseNetwork @Inject constructor(private val assets: MockAssets) : ReleaseDataSource {
    override suspend fun getLatest(endpoint: String): ReleaseResponse =
        withContext(Dispatchers.IO) { assets.read("release_latest.json") }
}
