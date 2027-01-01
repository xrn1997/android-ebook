plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.xrn1997.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ebook.find"
}

dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.compose.material.iconsExtended)
    ksp(libs.router.apt)
    implementation(libs.router)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":lib_book_common")))
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.bundles.androidx.compose.ui.test)
}
