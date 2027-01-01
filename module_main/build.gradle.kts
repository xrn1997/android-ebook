plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.xrn1997.hilt)
}

android {
    namespace = "com.ebook.main"
}

dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.coil.kt.compose)
    implementation(libs.androidx.compose.material.iconsExtended)
    implementation(libs.androidx.navigation.compose)
    ksp(libs.router.apt)
    implementation(libs.router)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.bundles.androidx.compose.ui.test)
}
