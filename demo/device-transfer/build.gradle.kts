plugins {
  id("signal-sample-app")
  alias(libs.plugins.compose.compiler)
}

android {
  namespace = "org.signal.devicetransfer.app"

  defaultConfig {
    applicationId = "org.signal.devicetransfer.app"

    ndk {
      abiFilters += setOf("arm64-v8a", "x86_64")
    }

    buildConfigField("String", "LIBSIGNAL_VERSION", "\"libsignal ${libs.versions.libsignal.client.get()}\"")
  }

  packaging {
    resources {
      excludes += setOf(
        "**/*.dylib",
        "**/*.dll"
      )
    }
    jniLibs {
      excludes += setOf(
        "**/libsignal_jni_testing.so",
        "**/*.dylib",
        "**/*.dll"
      )
      useLegacyPackaging = true
    }
  }
}

dependencies {
  implementation(project(":lib:device-transfer"))
  implementation(project(":core:ui"))

  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.compose.ui.tooling.preview)
  debugImplementation(libs.androidx.compose.ui.tooling.core)
}
