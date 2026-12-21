import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.testMedia

plugins {
  id("filmstrip.internal")
  alias(libs.plugins.multiplatform)
}

kotlin {
  jvmToolchain(
    libs.versions.jvmTarget
      .get()
      .toInt(),
  )
  applyDefaultHierarchyTemplate()

  listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
    target.binaries.framework {
      baseName = "IosHarness"
      isStatic = true
    }
  }
  macosArm64().binaries.framework {
    baseName = "IosHarness"
    isStatic = true
  }

  sourceSets {
    appleMain.dependencies {
      implementation(libs.kotlinx.coroutines.core)
    }

    appleTest.dependencies {
      implementation(kotlin("test"))
    }
  }
}

val harnessMedia =
  testMedia(
    name = "harness",
    specs =
      listOf(
        FixtureSpec("p1080_30", 1920, 1080, 30, 6.0, 48000, 2, bitrateKbps = 12_000),
        FixtureSpec("concat_a", 1920, 1080, 30, 3.0, 48000, 2, bitrateKbps = 12_000),
        FixtureSpec("concat_b", 1280, 720, 30, 3.0, 48000, 2, bitrateKbps = 6_000, hue = 120),
      ),
  )

val testMediaDirectory = harnessMedia.directory
val resultsDirectory = layout.projectDirectory.dir("results").asFile

val recordResults = providers.gradleProperty("filmstrip.recordResults").isPresent

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
  dependsOn(harnessMedia.download)
  environment("FILMSTRIP_FIXTURES", testMediaDirectory.absolutePath)
  environment("SIMCTL_CHILD_FILMSTRIP_FIXTURES", testMediaDirectory.absolutePath)

  if (recordResults) {
    environment("FILMSTRIP_RESULTS", resultsDirectory.absolutePath)
    environment("SIMCTL_CHILD_FILMSTRIP_RESULTS", resultsDirectory.absolutePath)

    val results = resultsDirectory
    doFirst { results.mkdirs() }
  }
}
