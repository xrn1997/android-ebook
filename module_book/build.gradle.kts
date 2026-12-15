import com.android.build.api.dsl.LibraryDefaultConfig
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins {
    alias(libs.plugins.xrn1997.android.component)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.xrn1997.hilt)
}
val isModule = project.findProperty("isModule").toString().toBoolean()
android {
    namespace = "com.ebook.book"
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 集成态（library）：consumer 规则随 AAR 传播给 module_app 的 R8。
        // AGP 9 双态下 defaultConfig 接收器按模式是具体类型，须经 is
        // LibraryDefaultConfig 智能转换两种模式才都编译通过（同 module_me
        // versionCode 的 ApplicationDefaultConfig 先例）；
        // 独立态（application）无 consumer 概念，此声明不生效。
        if (this is LibraryDefaultConfig) {
            consumerProguardFiles("consumer-rules.pro")
        }
    }

    buildTypes {
        release {
            // 独立态（isModule=true，application）：R8 在本模块执行，模块级尽早暴露规则缺口。
            // 集成态（isModule=false，library）：本标志必须为 false，否则 AGP 会对 library
            // 执行 R8 剥离类，导致 module_app 的 R8 找不到依赖（见 ADR-0024 修订）。
            isMinifyEnabled = isModule
            proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
        // ViewBinding 已随 Compose 全量迁移完成而移除（见 ADR-0001），无需保留配置项
    }
    testOptions {
        unitTests {
            // Robolectric 要读到合并后的资源（阅读器翻页测试里会取 R.string.*）
            isIncludeAndroidResources = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget("17")
    }
}
dependencies {
    implementation(fileTree("libs") { include("*.jar") })
    implementation(project(":lib_book_common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    ksp(libs.router.apt)
    implementation(libs.router)

    // Dagger
    ksp(libs.dagger.compiler)

    // Compose（Coil 经 lib_book_common 的 BookCover/Avatar 使用，本模块无直接 import）
    implementation(libs.androidx.compose.material.iconsExtended)
    // 导入页的存储权限链直接使用 PermissionX；lib_book_common 不再替单一消费者暴露它
    implementation(libs.permissionx)
    // Compose 页面 hiltViewModel()（替代 Fragment 的 viewModels() 注入路径）
    implementation(libs.androidx.hilt.navigation.compose)

    testImplementation(libs.junit)
    testImplementation(libs.turbine)
    // 导入测试下沉到本模块后复用 lib_book_common 的 Fake DAO / 书源假件；
    // testFixtures 只在测试类路径，不进入任何产物。
    testImplementation(testFixtures(project(":lib_book_common")))
    // Room 运行时：`ReadingProgressFlowTest` 要起内存库跑真 SQL（真仓库 + 真 DAO 的落库/回读互作，
    // 空库替身看不见）。room 在 lib_book_common 是 implementation、不传递到这里的编译类路径，
    // 而生产代码从不直接碰 Room（一律经 lib_ebook_db 的 DAO），所以只在测试类路径上补。
    testImplementation(libs.room.runtime)
    // Robolectric：ReaderPagerController 窗口状态机的 JVM 回归测试（只为提供 Context 与资源，
    // 不涉及 View/Compose 渲染）；与 lib_ebook_db 的 DAO 测试同一口径
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    // Compose UI 渲染回归：Robolectric 原生图形下真渲染，经 decorView.draw(Canvas) 同步取像素
    // （captureToImage 不可用：它走 PixelCopy + frame commit 回调，paused looper 不驱动、必超时），
    // 用来锁住「布局上存在、画出来被裁掉」这类只有渲染才能发现的缺陷（顶栏下载角标）。
    // ui-test-manifest 提供测试用 ComponentActivity，两者版本号由 compose BOM 约束
    // （testImplementation 继承 implementation 上的 platform(bom)）
    testImplementation(libs.bundles.androidx.compose.ui.test)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    // 基线仪器测试（ImportBaselineTest）用的 Hilt 测试脚手架：@HiltAndroidTest 需要
    // hilt-android-testing 提供 HiltTestApplication/HiltAndroidRule，且组件树要在
    // androidTest 这次编译里由 KSP 生成。xrn1997.hilt 约定插件只给 main 挂了
    // ksp/implementation，androidTest 的 kspAndroidTest 必须自行声明，
    // 否则注解不被处理、注入点全部为空。
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
}
