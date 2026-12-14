/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import com.android.build.api.dsl.LibraryExtension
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
 * Shared configuration for every Android library module.
 */
class SignalLibraryPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val libs = project.the<LibrariesForLibs>()
    val testLibs = project.the<LibrariesForTestLibs>()

    project.pluginManager.apply("com.android.library")
    project.pluginManager.apply("ktlint")
    project.pluginManager.apply("pseudo-locales")

    project.extensions.configure<LibraryExtension> {
      buildToolsVersion = libs.versions.buildTools.get()

      compileSdk {
        version = release(libs.versions.compileSdk.get().toInt())
      }

      defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        vectorDrawables.useSupportLibrary = true
      }

      testOptions {
        targetSdk = libs.versions.targetSdk.get().toInt()
      }

      compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
      }

      lint {
        targetSdk = libs.versions.targetSdk.get().toInt()
        disable += "InvalidVectorPath"
        lintConfig = project.rootDir.resolve("lint.xml")
      }
    }

    project.extensions.configure<KotlinAndroidProjectExtension> {
      compilerOptions {
        jvmTarget = JvmTarget.fromTarget(libs.versions.kotlinJvmTarget.get())
        suppressWarnings = true
      }
    }

    project.dependencies.apply {
      add("lintChecks", project(":lintchecks"))

      add("coreLibraryDesugaring", libs.android.tools.desugar)

      add("implementation", libs.androidx.core.ktx)
      add("implementation", libs.androidx.fragment.ktx)
      add("implementation", libs.androidx.annotation)
      add("implementation", libs.androidx.appcompat)
      add("implementation", libs.rxjava3.rxandroid)
      add("implementation", libs.rxjava3.rxjava)
      add("implementation", libs.rxjava3.rxkotlin)
      add("implementation", libs.kotlin.stdlib.jdk8)

      add("ktlintRuleset", libs.ktlint.twitter.compose)

      add("testImplementation", testLibs.junit.junit)
      add("testImplementation", testLibs.robolectric.robolectric)
      add("testImplementation", testLibs.androidx.test.core)
      add("testImplementation", testLibs.androidx.test.core.ktx)
    }

    configureScreenshotTests(project, libs, testLibs)
  }
}
