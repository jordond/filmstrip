package dev.jordond.filmstrip.convention

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.get
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

internal fun Project.configureFilmstripLibrary(
  android: Boolean = true,
  apple: Boolean = true,
  macOs: Boolean,
  web: Boolean,
  jvm: Boolean,
  published: Boolean = true,
) {
  extensions.configure<KotlinMultiplatformExtension> {
    configureShared(this@configureFilmstripLibrary, published)

    if (android) configureAndroid(this@configureFilmstripLibrary)
    if (apple) configureApple(this@configureFilmstripLibrary, macOs)
    if (web) configureWeb()
    if (jvm) jvm()
  }

  configureIosFloor()
  if (web) configureBrowserTests()
  if (published) configurePublishing()
}

internal fun Project.configureFilmstripJvmLibrary() {
  extensions.configure<KotlinMultiplatformExtension> {
    configureShared(this@configureFilmstripJvmLibrary, published = true)
    jvm()
  }

  configurePublishing()
}

@OptIn(ExperimentalAbiValidation::class)
private fun KotlinMultiplatformExtension.configureShared(
  project: Project,
  published: Boolean,
) {
  explicitApi()
  jvmToolchain(project.intVersion("jvmTarget"))
  applyDefaultHierarchyTemplate()

  if (published) {
    abiValidation {
      filters {
        exclude {
          annotatedWith.add("dev.jordond.filmstrip.InternalFilmstripApi")
          byNames.add("**.ComposableSingletons.**")
        }
      }
    }
  }

  compilerOptions {
    freeCompilerArgs.add("-Xexpect-actual-classes")
    optIn.add("dev.jordond.filmstrip.InternalFilmstripApi")
    optIn.add("dev.jordond.filmstrip.ExperimentalFilmstripApi")
  }

  sourceSets.commonTest.dependencies {
    implementation(kotlin("test"))
    implementation(project.library("kotlinx-coroutines-test"))
    implementation(project.library("kotest-assertions"))
    implementation(project.library("turbine"))
  }
}

fun Project.androidDeviceTests() {
  extensions.configure<KotlinMultiplatformExtension> {
    androidLibraryTarget()?.withDeviceTest {
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
      execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
  }
  dependencies.add("androidTestUtil", library("androidx-test-orchestrator"))
  dependencies.add("androidTestUtil", library("androidx-test-services"))
  configureDeviceTestShard()
}

private fun KotlinMultiplatformExtension.androidLibraryTarget(): KotlinMultiplatformAndroidLibraryTarget? =
  (this as ExtensionAware).extensions.findByType(KotlinMultiplatformAndroidLibraryTarget::class.java)

private fun KotlinMultiplatformExtension.configureAndroid(project: Project) {
  androidLibraryTarget()?.apply {
    namespace = project.androidNamespace()
    compileSdk = project.intVersion("sdk-compile")
    minSdk = project.intVersion("sdk-min")

    compilerOptions.jvmTarget.set(JvmTarget.fromTarget(project.version("jvmTarget")))

    withHostTest {
      isIncludeAndroidResources = true
    }
  }

  sourceSets.named("androidHostTest").configure {
    dependencies {
      implementation(project.library("mockk-android"))
      implementation(project.library("mockk-agent"))
    }
  }
}

@OptIn(ExperimentalWasmDsl::class)
private fun KotlinMultiplatformExtension.configureWeb() {
  js {
    useEsModules()
    browser()
  }
  wasmJs {
    browser()
  }
}

private fun KotlinMultiplatformExtension.configureApple(
  project: Project,
  macOs: Boolean,
) {
  val frameworkName = project.frameworkBaseName()

  listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
    target.binaries.framework {
      baseName = frameworkName
      isStatic = true
    }
  }

  if (macOs) {
    macosArm64()
  }

  targets.withType(KotlinNativeTarget::class.java).configureEach {
    compilations["main"].compileTaskProvider.configure {
      compilerOptions {
        freeCompilerArgs.add("-Xexport-kdoc")
      }
    }
  }
}

private fun Project.androidNamespace(): String {
  val trimmed = name.removePrefix("filmstrip-").removePrefix("filmstrip")
  return if (trimmed.isBlank()) version("group") else "${version("group")}.${trimmed.replace("-", ".")}"
}

private fun Project.frameworkBaseName(): String =
  name
    .split("-", "_", ".")
    .filter { it.isNotBlank() }
    .joinToString("") { part -> part.replaceFirstChar(Char::uppercase) }
