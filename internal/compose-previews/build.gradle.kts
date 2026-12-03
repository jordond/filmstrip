import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  id("filmstrip.internal")
  alias(libs.plugins.multiplatform)
  alias(libs.plugins.android.multiplatform.library)
  alias(libs.plugins.compose.compiler)
}

kotlin {
  jvmToolchain(
    libs.versions.jvmTarget
      .get()
      .toInt(),
  )

  android {
    namespace = "dev.jordond.filmstrip.compose.previews"
    compileSdk =
      libs.versions.sdk.compile
        .get()
        .toInt()
    minSdk =
      libs.versions.sdk.min
        .get()
        .toInt()
  }

  jvm()

  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    browser()
  }

  iosArm64()

  applyDefaultHierarchyTemplate()

  sourceSets {
    commonMain.dependencies {
      implementation(projects.filmstrip)
      implementation(projects.filmstripCompose)
      implementation(projects.filmstripComposeUi)
      implementation(libs.compose.runtime)
      implementation(libs.compose.ui)
      implementation(libs.compose.foundation)
      implementation(libs.compose.ui.tooling.preview)
    }
  }
}

dependencies {
  androidRuntimeClasspath(libs.compose.ui.tooling)
}
