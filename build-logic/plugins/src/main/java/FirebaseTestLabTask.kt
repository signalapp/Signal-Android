/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

import com.android.build.api.variant.BuiltArtifactsLoader
import com.android.build.api.variant.FilterConfiguration
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import javax.inject.Inject

/**
 * Runs an instrumentation test suite on Firebase Test Lab by shelling out to `gcloud firebase test android run`.
 *
 * The `gcloud` CLI must be installed and authenticated (`gcloud auth login` and a configured project, or an
 * activated service account) before invoking this task.
 */
@DisableCachingByDefault(because = "Executes tests on remote devices; results must never be served from the build cache")
abstract class FirebaseTestLabTask
@Inject
constructor(
  private val execOperations: ExecOperations,
  private val providers: ProviderFactory
) : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val appApkDirectory: DirectoryProperty

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val testApkDirectory: DirectoryProperty

  @get:Input
  abstract val devices: ListProperty<String>

  @get:Input
  abstract val useOrchestrator: Property<Boolean>

  @get:Input
  abstract val environmentVariables: MapProperty<String, String>

  @get:Input
  abstract val testTimeout: Property<String>

  @get:Input
  abstract val numFlakyTestAttempts: Property<Int>

  @get:Input
  @get:Optional
  abstract val gcloudProject: Property<String>

  @get:Input
  @get:Optional
  abstract val resultsBucket: Property<String>

  @get:Input
  @get:Optional
  abstract val resultsDir: Property<String>

  @get:Input
  @get:Optional
  abstract val testTargets: Property<String>

  @get:Input
  abstract val gcloudExecutable: Property<String>

  @get:Input
  abstract val extraArgs: ListProperty<String>

  @get:Input
  abstract val directoriesToPull: ListProperty<String>

  @get:Input
  @get:Optional
  abstract val appAbi: Property<String>

  @get:Internal
  abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

  init {
    directoriesToPull.convention(emptyList())
  }

  /**
   * Fills in everything that can be overridden with a `-Pftl.*` Gradle property, falling back to the given defaults.
   * `-Pftl.class` takes precedence over `-Pftl.testTargets`.
   */
  fun configureFromGradleProperties(
    defaultDevices: List<String>,
    defaultTimeout: String,
    defaultFlakyTestAttempts: Int,
    defaultTestTargets: String? = null
  ) {
    devices.set(gradleProperty("devices")?.splitToList(";") ?: defaultDevices)
    testTimeout.set(gradleProperty("timeout") ?: defaultTimeout)
    numFlakyTestAttempts.set(gradleProperty("numFlakyTestAttempts")?.toInt() ?: defaultFlakyTestAttempts)
    gcloudProject.set(gradleProperty("project"))
    resultsBucket.set(gradleProperty("resultsBucket"))
    resultsDir.set(gradleProperty("resultsDir"))
    testTargets.set(gradleProperty("class")?.let { "class $it" } ?: gradleProperty("testTargets") ?: defaultTestTargets)
    gcloudExecutable.set(gradleProperty("gcloud") ?: "gcloud")
    extraArgs.set(gradleProperty("extraArgs")?.splitToList(" ") ?: emptyList())
  }

  private fun gradleProperty(name: String): String? {
    return providers.gradleProperty("ftl.$name").orNull?.takeIf { it.isNotBlank() }
  }

  private fun String.splitToList(delimiter: String): List<String> {
    return split(delimiter).map { it.trim() }.filter { it.isNotEmpty() }
  }

  @TaskAction
  fun run() {
    val appApk = findApk(appApkDirectory.get(), "app", appAbi.orNull?.takeIf { it.isNotBlank() })
    val testApk = findApk(testApkDirectory.get(), "instrumentation test", null)

    val arguments = mutableListOf(
      gcloudExecutable.get(),
      "firebase", "test", "android", "run",
      "--type", "instrumentation",
      "--app", appApk.absolutePath,
      "--test", testApk.absolutePath,
      "--timeout", testTimeout.get(),
      "--num-flaky-test-attempts", numFlakyTestAttempts.get().toString()
    )

    devices.get().forEach { device ->
      arguments += listOf("--device", device)
    }

    if (useOrchestrator.get()) {
      arguments += "--use-orchestrator"
    }

    val environment = environmentVariables.get()
    if (environment.isNotEmpty()) {
      arguments += "--environment-variables"
      arguments += environment.entries.joinToString(",") { "${it.key}=${it.value}" }
    }

    val pulledDirectories = directoriesToPull.get()
    if (pulledDirectories.isNotEmpty()) {
      arguments += listOf("--directories-to-pull", pulledDirectories.joinToString(","))
    }

    gcloudProject.orNull?.takeIf { it.isNotBlank() }?.let { arguments += listOf("--project", it) }
    resultsBucket.orNull?.takeIf { it.isNotBlank() }?.let { arguments += listOf("--results-bucket", it) }
    resultsDir.orNull?.takeIf { it.isNotBlank() }?.let { arguments += listOf("--results-dir", it) }
    testTargets.orNull?.takeIf { it.isNotBlank() }?.let { arguments += listOf("--test-targets", it) }
    arguments += extraArgs.get()

    logger.lifecycle("Running Firebase Test Lab:\n  ${arguments.joinToString(" ")}")
    execOperations.exec {
      commandLine(arguments)
    }
  }

  /**
   * Resolves the APK this build produced from the variant's own output metadata. The directory listing can't be
   * trusted: APKs are named per version and ABI, so it also holds every earlier build's, plus this build's other
   * splits.
   */
  private fun findApk(directory: Directory, label: String, abi: String?): File {
    val elements = builtArtifactsLoader.get().load(directory)?.elements?.takeIf { it.isNotEmpty() }
      ?: throw GradleException("No $label APK found under ${directory.asFile.absolutePath}. Was the assemble task run?")

    if (abi != null) {
      val abiElement = elements.firstOrNull { element -> element.filters.any { it.filterType == FilterConfiguration.FilterType.ABI && it.identifier == abi } }
        ?: throw GradleException("No $label APK built for $abi under ${directory.asFile.absolutePath}.")

      return File(abiElement.outputFile)
    }

    val element = elements.firstOrNull { it.filters.isEmpty() }
      ?: throw GradleException("The $label APK is split by ${elements.flatMap { it.filters }.joinToString { it.filterType.name }} with no universal output to run on Test Lab.")

    return File(element.outputFile)
  }
}
