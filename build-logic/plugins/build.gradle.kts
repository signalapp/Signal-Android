plugins {
  `kotlin-dsl`
  alias(libs.plugins.ktlint)
}

java {
  sourceCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
  targetCompatibility = JavaVersion.toVersion(libs.versions.javaVersion.get())
}

kotlin {
  jvmToolchain {
    languageVersion.set(JavaLanguageVersion.of(libs.versions.kotlinJvmTarget.get()))
  }
  compilerOptions {
    suppressWarnings = true
  }
}

dependencies {
  implementation(libs.kotlin.gradle.plugin)
  implementation(libs.android.library)
  implementation(libs.android.application)
  implementation(testLibs.compose.screenshot.plugin)
  implementation(libs.ktlint)
  implementation(project(":tools"))

  // These allow us to reference the dependency catalog inside of our compiled plugins
  implementation(files(libs.javaClass.superclass.protectionDomain.codeSource.location))
  implementation(files(testLibs.javaClass.superclass.protectionDomain.codeSource.location))
}

gradlePlugin {
  plugins {
    register("ktlint") {
      id = "ktlint"
      implementationClass = "KtlintPlugin"
    }
    register("signalLibrary") {
      id = "signal-library"
      implementationClass = "SignalLibraryPlugin"
    }
    register("signalSampleApp") {
      id = "signal-sample-app"
      implementationClass = "SignalSampleAppPlugin"
    }
    register("pseudoLocales") {
      id = "pseudo-locales"
      implementationClass = "PseudoLocalesPlugin"
    }
    register("licenses") {
      id = "licenses"
      implementationClass = "LicensesPlugin"
    }
    register("translations") {
      id = "translations"
      implementationClass = "TranslationsPlugin"
    }
    register("dependencyVerification") {
      id = "dependency-verification"
      implementationClass = "DependencyVerificationPlugin"
    }
  }
}

ktlint {
  filter {
    exclude { element ->
      element.file.path.contains("/build/generated-sources")
    }
  }
}
