/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.accessors.dm.LibrariesForLibs
import org.gradle.accessors.dm.LibrariesForTestLibs
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.assign
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.project
import org.gradle.kotlin.dsl.the
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Shared configuration for the demo apps.
 */
class SignalSampleAppPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val libs = project.the<LibrariesForLibs>()
    val testLibs = project.the<LibrariesForTestLibs>()

    project.pluginManager.apply("com.android.application")
    project.pluginManager.apply("ktlint")

    project.extensions.configure<ApplicationExtension> {
      buildToolsVersion = libs.versions.buildTools.get()

      compileSdk {
        version = release(libs.versions.compileSdk.get().toInt())
      }

      defaultConfig {
        versionCode = 1
        versionName = "1.0"

        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
      }

      compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
      }

      buildFeatures {
        buildConfig = true
        compose = true
      }
    }

    project.extensions.configure<KotlinAndroidProjectExtension> {
      compilerOptions {
        jvmTarget = JvmTarget.fromTarget(libs.versions.kotlinJvmTarget.get())
        suppressWarnings = true
      }
    }

    project.dependencies.apply {
      add("coreLibraryDesugaring", libs.android.tools.desugar)

      add("implementation", project(":core:util"))

      add("implementation", libs.androidx.core.ktx)
      add("implementation", libs.androidx.fragment.ktx)
      add("implementation", libs.androidx.annotation)
      add("implementation", libs.androidx.appcompat)
      add("implementation", libs.rxjava3.rxandroid)
      add("implementation", libs.rxjava3.rxjava)
      add("implementation", libs.rxjava3.rxkotlin)
      add("implementation", libs.material.material)
      add("implementation", libs.androidx.constraintlayout)
      add("implementation", libs.kotlin.stdlib.jdk8)
      add("implementation", libs.androidx.activity.compose)
      add("implementation", platform(libs.androidx.compose.bom))
      add("implementation", libs.androidx.compose.material3)

      add("ktlintRuleset", libs.ktlint.twitter.compose)

      add("testImplementation", testLibs.junit.junit)
      add("testImplementation", testLibs.robolectric.robolectric)
      add("testImplementation", testLibs.androidx.test.core)
      add("testImplementation", testLibs.androidx.test.core.ktx)
    }

    configureScreenshotTests(project, libs, testLibs)
  }
}
