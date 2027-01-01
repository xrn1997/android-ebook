pluginManagement {
    includeBuild("build-logic")
    repositories {
        // 阿里云 google 镜像：AGP / AndroidX 制品默认走 dl.google.com，国内干净环境（无 Gradle 缓存）易解析失败
        maven("https://maven.aliyun.com/repository/google")
        google()
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://www.jitpack.io")
        maven("https://mirrors.cloud.tencent.com/maven")
        maven("https://maven.aliyun.com/repository/apache-snapshots")
        maven("https://central.sonatype.com/repository/maven-snapshots/")
        mavenCentral()
        gradlePluginPortal()
    }
}

// org.gradle.toolchains.foojay-resolver-convention 插件自动注册 repository("foojay")，
// 无需手写 toolchainManagement 块（Gradle 9 下载 JDK toolchain 所需，否则 sync 失败）
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

val commonGroup = "io.github.xrn1997"
val commonArtifact = "common"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // 只向发布仓库查询 common，避免其他仓库拒绝访问时中断解析。
        exclusiveContent {
            forRepository { mavenCentral { name = "CommonReleases" } }
            filter { includeModule(commonGroup, commonArtifact) }
        }
        // 阿里云 google 镜像：AGP / AndroidX 制品默认走 dl.google.com，国内干净环境（无 Gradle 缓存）易解析失败
        maven("https://maven.aliyun.com/repository/google")
        google()
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://www.jitpack.io")
        maven("https://mirrors.cloud.tencent.com/maven")
        maven("https://maven.aliyun.com/repository/apache-snapshots")
        maven("https://central.sonatype.com/repository/maven-snapshots/")
        mavenCentral()
    }
}

// 本地联调使用 -PlocalCommon=true，源码位置见 lib-common-build/settings.gradle.kts。
if (providers.gradleProperty("localCommon").orNull.toBoolean()) {
    includeBuild("lib-common-build") {
        dependencySubstitution {
            substitute(module("$commonGroup:$commonArtifact"))
                .using(project(":lib_common"))
        }
    }
}

rootProject.name = "android-ebook"
include(":module_app")
include(":lib_book_common")
include(":lib_book_source")
include(":module_main")
include(":module_book")
include(":module_find")
include(":module_me")
include(":lib_ebook_api")
include(":module_login")
include(":lib_ebook_db")
