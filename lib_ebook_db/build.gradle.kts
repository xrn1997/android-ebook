plugins {
    alias(libs.plugins.xrn1997.android.library)
    alias(libs.plugins.xrn1997.hilt)
    alias(libs.plugins.xrn1997.android.room)
    id("kotlin-parcelize")
}

android {
    namespace = "com.ebook.db"
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(libs.androidx.core.ktx)

    // 迁移测试在桌面运行原生 SQLite，Android AAR 只带设备 ABI。
    testImplementation(libs.sqlite.bundled.jvm)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
