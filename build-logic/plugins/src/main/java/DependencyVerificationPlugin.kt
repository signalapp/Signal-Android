/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Registers the tasks used to keep gradle/verification-metadata.xml up to date. Apply it to the root project.
 */
class DependencyVerificationPlugin : Plugin<Project> {
  companion object {
    private const val SYNC_TASK_NAME = "syncCrossPlatformVerification"
    private val PLATFORMS = listOf("linux", "osx", "windows")
  }

  override fun apply(project: Project) {
    val syncTask = project.tasks.register(SYNC_TASK_NAME) {
      group = "Verification"
      description = "Resolves every OS variant ($PLATFORMS) of platform-specific dependencies so their checksums can be written to verification-metadata.xml regardless of host OS."
    }

    // Only parse the (large) metadata file when this task is actually requested, to avoid slowing normal builds.
    if (project.gradle.startParameter.taskNames.any { it.substringAfterLast(':') == SYNC_TASK_NAME }) {
      val metadataFile = project.rootProject.file("gradle/verification-metadata.xml")
      val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(metadataFile)
      val components = doc.getElementsByTagName("component")
      val resolvedFiles = project.files()

      for (i in 0 until components.length) {
        val component = components.item(i) as Element
        val group = component.getAttribute("group")
        val name = component.getAttribute("name")
        val version = component.getAttribute("version")
        val prefix = "$name-$version-"

        val extensions = mutableSetOf<String>()
        val artifacts = component.getElementsByTagName("artifact")
        for (j in 0 until artifacts.length) {
          val artifactName = (artifacts.item(j) as Element).getAttribute("name")
          if (!artifactName.startsWith(prefix)) {
            continue
          }

          val rest = artifactName.removePrefix(prefix)
          val dot = rest.lastIndexOf('.')
          if (dot <= 0) {
            continue
          }

          if (rest.substring(0, dot) in PLATFORMS) {
            extensions += rest.substring(dot + 1)
          }
        }
        if (extensions.isEmpty()) continue

        // A configuration per component+version: putting multiple versions of the same module in one
        // configuration would trigger version-conflict resolution and collapse them to the newest one.
        val configuration = project.configurations.create("crossPlatformVerification_${group.replace('.', '_')}_${name}_${version.replace(Regex("[^A-Za-z0-9]"), "_")}") {
          isCanBeConsumed = false
          isCanBeResolved = true
          isTransitive = false
        }
        for (extension in extensions) {
          for (platform in PLATFORMS) {
            project.dependencies.add(configuration.name, "$group:$name:$version:$platform@$extension")
          }
        }
        resolvedFiles.from(configuration.incoming.files)
      }

      syncTask.configure {
        inputs.files(resolvedFiles)
        doLast {
          println("Resolved ${resolvedFiles.files.size} cross-platform artifact(s) for verification.")
        }
      }
    }

    // Has to be a little funny and call out to the shell so that we can pass in the proper args.
    val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    val wrapper = if (isWindows) listOf("cmd", "/c", "gradlew.bat") else listOf("./gradlew")

    project.tasks.register<UpdateVerificationMetadataTask>("updateVerificationMetadata") {
      group = "Verification"
      description = "Rebuilds gradle/verification-metadata.xml with checksums for all current dependencies on the host platform and every other OS variant (linux/osx/windows)."
      metadataFile.set(project.rootProject.layout.projectDirectory.file("gradle/verification-metadata.xml"))
      rootDirectory.set(project.rootProject.layout.projectDirectory)
      wrapperCommand.set(wrapper)
    }
  }
}
