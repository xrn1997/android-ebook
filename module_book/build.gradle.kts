import com.xrn1997.convention.useMockNetwork

plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.xrn1997.hilt)
}

android {
    namespace = "com.ebook.book"
    defaultConfig.testInstrumentationRunner = "com.ebook.book.BookTestRunner"
    if (!providers.gradleProperty("isModule").orNull.toBoolean()) {
        sourceSets.getByName("androidTest").useMockNetwork(project)
    }
}

dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    ksp(libs.router.apt)
    implementation(libs.router)
    implementation(libs.androidx.compose.material.iconsExtended)
    implementation(libs.permissionx)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

    testImplementation(libs.junit)
    testImplementation(libs.turbine)
    testImplementation(testFixtures(project(":lib_book_common")))
    testImplementation(testFixtures(project(":lib_ebook_api")))
    testImplementation(libs.room.runtime)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.bundles.androidx.compose.ui.test)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
}
