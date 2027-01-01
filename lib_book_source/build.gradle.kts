import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.jvm.toolchain.JavaToolchainService

plugins {
    alias(libs.plugins.xrn1997.android.library)
    alias(libs.plugins.xrn1997.android.native)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ebook.source"
    // 约定插件给的是 release 最小集（只 arm64-v8a）；模拟器调试在这里显式放宽，
    // 放宽点写在模块里而不是插件里，是为了让「谁多带了一份内核」当场可见
    buildTypes.getByName("debug").ndk.abiFilters += "x86_64"
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    // 解析器消费 api 层契约（BookSourceRule/实体模型）与 db 实体（BookParser 签名）
    api(project(":lib_ebook_api"))
    api(project(":lib_ebook_db"))
    implementation(libs.jsoup)
    implementation(libs.common)
    // 规则解析与沙箱消息直接使用 JSON，独立声明编译依赖。
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // 桥接层直接使用 runner，无 UI 测试依赖。
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
}

// 桌面桥只在显式验收时构建，常规单测无需本机 C 工具链。
val desktopJsDir = layout.buildDirectory.dir("desktop-js")
val windowsHost = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val desktopLibraryName = if (windowsHost) "ebook_js.dll" else "libebook_js.so"

// Windows 上裸调 `bash` 会命中 System32 的 WSL bash，编出来的是 Linux .so，Windows JVM 加载不了——
// 必须显式用 Git Bash。非默认安装位用 GIT_BASH 环境变量指。
fun desktopBash(): String {
    if (!windowsHost) return "bash"
    val candidates = listOfNotNull(
        System.getenv("GIT_BASH")?.let { "$it\\bin\\bash.exe" },
        System.getenv("GIT_BASH"),
        "C:\\Program Files\\Git\\bin\\bash.exe",
        "C:\\Program Files (x86)\\Git\\bin\\bash.exe",
    )
    return candidates.firstOrNull { it.isNotBlank() && File(it).isFile }
        ?: throw GradleException(
            "找不到 Git Bash（Windows 上裸 bash 是 WSL 的，编不出 .dll）。" +
                "装 Git for Windows 或设 GIT_BASH 指向其安装根目录",
        )
}

val buildDesktopJsLib = tasks.register<Exec>("buildDesktopJsLib") {
    group = "verification"
    description = "用 MinGW-w64 或 Linux gcc 构建桌面 QuickJS 桥"
    val script = rootProject.file("scripts/build-desktop-js.sh")
    val jdk = project.extensions.getByType<JavaToolchainService>().compilerFor {
        languageVersion.set(JavaLanguageVersion.of(17))
    }.map { it.metadata.installationPath }
    val platform = if (windowsHost) "win32" else "linux"
    inputs.file(script)
    inputs.files(
        rootProject.fileTree("third_party/quickjs") { include("*.c", "*.h", "VERSION") },
        fileTree("src/main/cpp/bridge") { include("**/*.cpp", "**/*.h", "**/*.hpp") },
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(jdk.map { it.file("include/jni.h") })
    inputs.file(jdk.map { it.file("include/$platform/jni_md.h") })
    inputs.property("platform", platform)
    inputs.property("mingwBin", providers.environmentVariable("MINGW_BIN").orElse(""))
    outputs.file(desktopJsDir.map { it.file(desktopLibraryName) })

    workingDir = rootDir
    doFirst {
        commandLine(desktopBash(), "scripts/build-desktop-js.sh")
        environment("JAVA_HOME", jdk.get().asFile.absolutePath)
    }
}

tasks.withType<Test>().configureEach {
    mustRunAfter(buildDesktopJsLib)
    inputs.files(desktopJsDir.map { it.asFileTree.matching { include(desktopLibraryName) } })
        .withPathSensitivity(PathSensitivity.NONE)
    // QuickJsNative 用 System.loadLibrary("ebook_js")；目录里没有库时加载失败 →
    // QuickJsNative.loaded=false → DesktopJsHostTest 按 assume 跳过，其余用例不受影响
    systemProperty("java.library.path", desktopJsDir.get().asFile.absolutePath)
    // 语料录制是显式动作：-Pcorpus.record / -Pcorpus.batch 一族透传给测试 JVM
    listOf("corpus.record", "corpus.keyword", "corpus.batch", "corpus.batchOffset", "corpus.batchLimit",
        "corpus.keywords", "corpus.conn").forEach { name ->
        (project.findProperty(name) as String?)?.let { systemProperty(name, it) }
    }
}

// 显式验证时要求真内核整套通过。普通 test 仍允许没有桌面库的开发环境。
tasks.register("verifyDesktopJs") {
    group = "verification"
    description = "构建桌面 QuickJS 桥并确认宿主用例全部执行"
    val filtered = gradle.startParameter.taskRequests.any { request ->
        request.args.any { it.substringBefore('=') == "--tests" }
    }
    val tests = tasks.named<Test>("testDebugUnitTest")
    val report = tests.map {
        it.reports.junitXml.outputLocation.get().file("TEST-com.ebook.source.sandbox.DesktopJsHostTest.xml")
    }
    dependsOn(buildDesktopJsLib, tests)
    inputs.file(report)
    doLast {
        check(!filtered) { "verifyDesktopJs 需要完整测试，请与 --tests 筛选分开运行" }
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val suite = factory.newDocumentBuilder().parse(report.get().asFile).documentElement
        val count = suite.getAttribute("tests").toInt()
        check(count > 0 && listOf("skipped", "failures", "errors").all { suite.getAttribute(it) == "0" }) {
            "DesktopJsHostTest 未完整执行，请检查桌面 QuickJS 桥能否加载"
        }
        logger.lifecycle("DesktopJsHostTest 已通过 $count 条真内核用例")
    }
}
