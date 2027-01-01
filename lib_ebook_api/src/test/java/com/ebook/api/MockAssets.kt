package com.ebook.api

import com.ebook.api.utils.MockAssets
import com.ebook.api.utils.NetworkModule
import java.io.File

internal fun mockAssets() = MockAssets(NetworkModule.providesNetworkJson()) {
    File("src/mock/assets", it).inputStream()
}
