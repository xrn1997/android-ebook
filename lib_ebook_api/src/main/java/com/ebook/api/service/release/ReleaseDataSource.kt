package com.ebook.api.service.release

import com.ebook.api.entity.ReleaseResponse

/** 匿名获取指定端点的最新版本。来源顺序、失败回退与 APK 选择由调用方决定。 */
interface ReleaseDataSource {
    suspend fun getLatest(endpoint: String): ReleaseResponse
}
