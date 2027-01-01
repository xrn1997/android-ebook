import com.android.build.api.dsl.ApplicationExtension
import com.xrn1997.convention.useMockNetwork
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure

class AndroidComponentConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val standalone = providers.gradleProperty("isModule").orNull.toBoolean()
        if (standalone) {
            apply(plugin = "xrn1997.android.application")
            apply(plugin = "therouter")
            extensions.configure<ApplicationExtension> {
                defaultConfig {
                    versionCode = 1
                    versionName = "1.0.0"
                }
                sourceSets.getByName("main") {
                    manifest.srcFile("src/main/module/AndroidManifest.xml")
                    res.directories.add("src/main/module/res")
                    kotlin.directories.add("src/main/test")
                    kotlin.directories.add(rootProject.file("debug-host/src").path)
                    useMockNetwork(target)
                }
            }
        } else {
            apply(plugin = "xrn1997.android.library")
        }
        apply(plugin = "xrn1997.android.compose")
    }
}
