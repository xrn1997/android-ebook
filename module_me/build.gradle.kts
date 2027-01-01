plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.xrn1997.hilt)
}

android {
    namespace = "com.ebook.me"
}

dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.okhttp.core)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.router)
    ksp(libs.router.apt)
    implementation(libs.androidx.compose.material.iconsExtended)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":lib_book_common")))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.bundles.androidx.compose.ui.test)
    testImplementation(testFixtures(project(":lib_ebook_api")))
}
