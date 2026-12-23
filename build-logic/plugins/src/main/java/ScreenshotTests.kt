/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import com.android.build.api.dsl.CommonExtension
import org.gradle.accessors.dm.LibrariesForLibs
import org.gradle.accessors.dm.LibrariesForTestLibs
import org.gradle.api.Project
import org.gradle.kotlin.dsl.getByType

/**
 * Enables compose screenshot testing once the compose compiler plugin is applied to [project].
 */
internal fun configureScreenshotTests(project: Project, libs: LibrariesForLibs, testLibs: LibrariesForTestLibs) {
  project.pluginManager.withPlugin("org.jetbrains.kotlin.plugin.compose") {
    project.extensions.getByType<CommonExtension>().experimentalProperties["android.experimental.enableScreenshotTest"] = true

    project.pluginManager.apply("com.android.compose.screenshot")

    project.dependencies.add("screenshotTestImplementation", testLibs.compose.screenshot.validation.api)
    project.dependencies.add("screenshotTestImplementation", libs.androidx.compose.ui.tooling.core)
    project.dependencies.add("screenshotTestImplementation", libs.androidx.compose.ui.tooling.preview)
  }
}
