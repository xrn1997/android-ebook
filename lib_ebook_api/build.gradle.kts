plugins {
    alias(libs.plugins.xrn1997.android.library)
    alias(libs.plugins.xrn1997.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ebook.api"
    testFixtures.enable = true
}

dependencies {
    implementation(libs.retrofit.converter.scalars)
    api(libs.retrofit.kotlin.serialization)
    api(libs.okhttp.core)
    implementation(libs.okhttp.logging)

    // 书库位置对外保留 JsonObject，跨端扩展字段原样交由调用方处理。
    api(libs.kotlinx.serialization.json)

    implementation(libs.jsoup)
    implementation(libs.androidx.core.ktx)
    api(libs.common)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
