/*
 * Copyright 2022 The Android Open Source Project
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       https://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.therouter.plugin.TheRouterExtension
import com.therouter.plugin.agp8.TheRouterTask
import com.xrn1997.convention.configureKotlinAndroid
import com.xrn1997.convention.configurePrintApksTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.named

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            apply(plugin = "com.android.application")

            extensions.configure<ApplicationExtension> {
                configureKotlinAndroid(this)
                defaultConfig.targetSdk = 37
                buildTypes.getByName("release") {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    proguardFile(getDefaultProguardFile("proguard-android-optimize.txt"))
                }
            }
            pluginManager.withPlugin("therouter") {
                extensions.configure<ApplicationAndroidComponentsExtension> {
                    onVariants { variant ->
                        val name = variant.name.replaceFirstChar { it.uppercase() }
                        val routes = tasks.named<TheRouterTask>("theRouterTransformWith$name")
                        val assets = objects.directoryProperty()
                        variant.sources.assets?.addGeneratedSourceDirectory(routes) { assets }
                        routes.configure {
                            outputs.dir(assets)
                            // 注解是路由的唯一来源。每个变体从空表重建，不回读其他变体或上次的映射。
                            doFirst {
                                (this as TheRouterTask).setTheRouterExtension(TheRouterExtension().apply {
                                    assetRouteMapPath = assets.file("therouter/routeMap.json").get().asFile.path
                                    checkRouteMap = "delete"
                                })
                            }
                        }
                    }
                }
            }
            extensions.configure<ApplicationAndroidComponentsExtension> {
                configurePrintApksTask(this)
            }
        }
    }
}
