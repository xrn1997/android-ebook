plugins {
    alias(libs.plugins.xrn1997.android.library)
    alias(libs.plugins.xrn1997.android.compose)
    alias(libs.plugins.xrn1997.hilt)
    alias(libs.plugins.kotlin.serialization)
}
android {
    namespace = "com.ebook.common"
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
    testFixtures.enable = true
}

dependencies {
    api(libs.common)
    api(project(":lib_ebook_api"))
    api(project(":lib_ebook_db"))
    api(project(":lib_book_source"))
    api(libs.androidx.activity.ktx)
    api(libs.androidx.activity.compose)
    api(libs.androidx.lifecycle.livedata.ktx)
    api(libs.androidx.lifecycle.runtimeCompose)
    api(libs.androidx.lifecycle.viewModelCompose)
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.runtime)
    ksp(libs.router.apt)
    api(libs.router)
    api(libs.dagger)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.coil.kt.compose)
    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.juniversalchardet)
    implementation(libs.room.runtime)

    testFixturesApi(libs.junit)
    testFixturesApi(libs.kotlinx.coroutines.test)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.logging)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.bundles.androidx.compose.ui.test)
    testImplementation(testFixtures(project(":lib_ebook_api")))
}
