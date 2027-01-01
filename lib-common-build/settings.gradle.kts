// 只替换 common。库的版本目录和约定插件均来自其自身仓库，不引入示例应用。
pluginManagement {
    includeBuild("../../android-foundation/build-logic") { name = "foundation-build-logic" }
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

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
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
    }
    versionCatalogs {
        create("libs") {
            from(files("../../android-foundation/gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "lib-common-build"

include(":lib_common")
project(":lib_common").projectDir = File("../../android-foundation/lib_common")

// 独立 build 目录：避免与 android-foundation 自身构建共享 lib_common/build（Windows 文件锁冲突）
gradle.beforeProject {
    if (name == "lib_common") {
        layout.buildDirectory = File(rootDir, "build/lib_common")
    }
}
