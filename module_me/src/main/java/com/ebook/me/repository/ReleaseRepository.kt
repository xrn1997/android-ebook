package com.ebook.me.repository

import com.ebook.api.entity.ReleaseResponse
import com.ebook.api.service.release.ReleaseDataSource
import com.ebook.me.util.AppVersion
import com.xrn1997.common.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** 按优先级返回首个版本可解析的发布。没有可用安装包时仍展示发布说明。 */
@Singleton
class ReleaseRepository @Inject constructor(
    private val releaseDataSource: ReleaseDataSource,
) {

    suspend fun checkLatestRelease(): ReleaseCheckResult? = withContext(Dispatchers.IO) {
        for (endpoint in RELEASE_ENDPOINTS) {
            val response = try {
                releaseDataSource.getLatest(endpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "发布源请求失败：$endpoint，${e.javaClass.simpleName}")
                null
            } ?: continue

            val tag = response.tagName?.trim().orEmpty()
            val result = ReleaseCheckResult(tag, response.body.orEmpty(), response.apkUrl())
            if (result.version != null) return@withContext result
        }
        null
    }

    private fun ReleaseResponse.apkUrl(): String? = assets.orEmpty().firstNotNullOfOrNull { asset ->
        if (asset.name?.endsWith(".apk", ignoreCase = true) != true) return@firstNotNullOfOrNull null
        asset.browserDownloadUrl?.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?.toString()
    }

    private companion object {
        const val TAG = "ReleaseRepository"
        val RELEASE_ENDPOINTS = listOf(
            "https://api.github.com/repos/xrn1997/android-ebook/releases/latest",
            "https://api.gitcode.com/api/v5/repos/xrn1997/android-ebook/releases/latest",
        )
    }
}

/** [remoteTag] 是平台原始版本标签，[apkDownloadUrl] 为空时隐藏下载入口。 */
data class ReleaseCheckResult(
    val remoteTag: String,
    val body: String,
    val apkDownloadUrl: String?,
) {
    internal val version = AppVersion.parse(remoteTag)
}
