/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import com.android.build.api.variant.AndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register

/**
 * Adds the [org.signal.buildtools.PseudoLanguage] translations of a module's English strings to its debug builds, which
 * unit tests and previews use, so layouts can be stress tested against them without shipping them. Apply it after
 * the Android plugin.
 */
class PseudoLocalesPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val moduleEnglishStrings = project.layout.projectDirectory.file("src/main/res/values/strings.xml")
    val androidComponents = project.extensions.getByName("androidComponents") as AndroidComponentsExtension<*, *, *>

    androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
      if (!moduleEnglishStrings.asFile.exists()) {
        return@onVariants
      }

      val task = project.tasks.register<GeneratePseudoLocalesTask>("generate${variant.name.replaceFirstChar { it.uppercase() }}PseudoLocales") {
        englishStrings.set(moduleEnglishStrings)
      }
      variant.sources.res?.addGeneratedSourceDirectory(task, GeneratePseudoLocalesTask::outputDirectory)
    }
  }
}
