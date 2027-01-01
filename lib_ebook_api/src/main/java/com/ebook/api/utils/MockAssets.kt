package com.ebook.api.utils

import android.content.Context
import com.ebook.api.entity.LoginDTO
import com.ebook.api.entity.User
import com.xrn1997.common.dto.RespDTO
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/** 模拟服务共用登录样本。首次读取和解码由调用方在 IO 线程完成。 */
@Singleton
class MockAssets internal constructor(
    internal val json: Json,
    private val open: (String) -> InputStream,
) {
    @Inject
    constructor(@ApplicationContext context: Context, json: Json) : this(json, context.assets::open)

    internal val user: User by lazy { requireNotNull(read<RespDTO<LoginDTO>>(LOGIN).data?.user) }

    @OptIn(ExperimentalSerializationApi::class)
    internal inline fun <reified T> read(file: String): T = open(file).use { json.decodeFromStream(it) }

    internal companion object {
        const val LOGIN = "user_login.json"
    }
}
