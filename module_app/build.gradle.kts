import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonSlurper
import java.util.zip.ZipFile
import com.xrn1997.convention.useMockNetwork
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    alias(libs.plugins.xrn1997.android.application)
    id("therouter")
    alias(libs.plugins.xrn1997.hilt)
}

// 发版只改这一处。版本判据见 docs/versioning-practice.md。
val APP_VERSION_NAME = "1.4.0"

fun versionCodeOf(versionName: String): Int {
    val parts = versionName.substringBefore('-').split('.')
    require(parts.size == 3) { "版本号需要三段数字：$versionName" }
    val (major, minor, patch) = parts.map { part ->
        part.toIntOrNull()?.takeIf { it >= 0 && it.toString() == part }
            ?: error("版本号含非法数字段：$versionName")
    }
    require(minor <= 999 && patch <= 999) { "MINOR 和 PATCH 不能超过 999：$versionName" }
    val code = major * 1_000_000L + minor * 1_000L + patch
    require(code in 1..2_100_000_000L) { "versionCode 超出范围：$code" }
    return code.toInt()
}

android {
    namespace = "com.ebook"
    defaultConfig {
        applicationId = "com.ebook"
        versionName = APP_VERSION_NAME
        versionCode = versionCodeOf(APP_VERSION_NAME)
    }
    flavorDimensions += "network"
    productFlavors {
        create("real") {
            dimension = "network"
        }
        create("mock") {
            dimension = "network"
            applicationIdSuffix = ".mock"
        }
    }
    sourceSets.getByName("mock").useMockNetwork(project)
    buildTypes.getByName("release").proguardFile("proguard-rules.pro")
}
val isModule = project.findProperty("isModule").toString().toBoolean()
dependencies {
    implementation(project(":lib_book_common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    if (!isModule) {
        implementation(project(":module_main"))
        implementation(project(":module_find"))
        implementation(project(":module_me"))
        implementation(project(":module_book"))
        implementation(project(":module_login"))
    }
}

val releaseApks = objects.directoryProperty()
androidComponents.onVariants(androidComponents.selector().withName("realRelease")) {
    releaseApks.set(it.artifacts.get(SingleArtifact.APK))
}

// 联调允许验证混淆，正式验收只接受指定坐标和真实数据源。
tasks.register("verifyRelease") {
    group = "verification"
    description = "验证正式 common 依赖并构建真实发布包与阅读模块设备测试包"
    if (isModule || providers.gradleProperty("localCommon").orNull.toBoolean()) {
        doLast { error("请使用 isModule=false 并关闭 localCommon 后验证正式发布") }
        return@register
    }

    val common = libs.common.get()
    val expected = "${common.module}:${common.version}"
    val published = configurations.named("realReleaseRuntimeClasspath").map { runtime ->
        runtime.incoming.resolutionResult.allComponents.any {
            val id = it.id
            id is ModuleComponentIdentifier && id.moduleIdentifier == common.module && id.version == common.version
        }
    }
    dependsOn("assembleRealRelease", ":module_book:assembleDebugAndroidTest")
    val mockAssets = rootProject.file("lib_ebook_api/src/mock/assets")
    inputs.property("publishedCommon", published)
    inputs.dir(releaseApks)
    inputs.dir(mockAssets)
    doLast {
        check(published.get()) { "正式运行时未解析到发布依赖 $expected" }
        val samples = mockAssets.walkTopDown().filter { it.isFile }
            .map { "assets/" + it.relativeTo(mockAssets).invariantSeparatorsPath }.toSet()
        val apks = releaseApks.get().asFileTree.matching { include("**/*.apk") }.files
        check(apks.isNotEmpty()) { "找不到真实发布包" }
        for (apk in apks) ZipFile(apk).use { zip ->
            check(samples.none { zip.getEntry(it) != null }) { "${apk.name} 含 mock 资产" }
            val routes = checkNotNull(zip.getEntry("assets/therouter/routeMap.json")) { "缺少路由表" }
            val entries = zip.getInputStream(routes).use { JsonSlurper().parse(it) as List<*> }
            val paths = entries.map { (it as Map<*, *>)["path"] as String }
            check(paths.isNotEmpty() && paths.none(String::isBlank) && paths.distinct().size == paths.size) {
                "路由表为空或路径冲突"
            }
        }
    }
}
