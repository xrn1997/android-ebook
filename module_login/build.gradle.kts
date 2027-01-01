plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.xrn1997.hilt)
}

android {
    namespace = "com.ebook.login"
}

dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    ksp(libs.router.apt)
    implementation(libs.router)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":lib_book_common")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.bundles.androidx.compose.ui.test)
}
