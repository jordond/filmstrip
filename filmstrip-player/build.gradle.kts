import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.bootIosSimulatorForTests
import dev.jordond.filmstrip.convention.pureTests
import dev.jordond.filmstrip.convention.testmedia.FixturePatch
import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.FixtureTransfer
import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia
import dev.jordond.filmstrip.convention.usesHostFfmpeg
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
  id("filmstrip.library")
}

androidDeviceTests()
pureTests()

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.filmstripCore)
      api(projects.filmstripEffects)
      api(projects.filmstripTransform)
    }

    androidMain {
      dependencies {
        implementation(libs.media3.exoplayer)
        implementation(libs.media3.transformer)
        implementation(libs.media3.inspector.frame)
        api(projects.filmstripTransformMedia3)
        implementation(libs.androidx.core)
      }
    }

    appleMain.dependencies {
      api(projects.filmstripTransformAvfoundation)
    }

    webMain.dependencies {
      api(projects.filmstripTransformWebcodecs)
    }

    jvmMain.dependencies {
      api(projects.filmstripTransformFfmpeg)
    }

    commonTest.dependencies {
      implementation(projects.filmstripTestFixtures)
      implementation(projects.filmstripEffectsFilters)
    }

    named("androidDeviceTest") {
      kotlin.srcDir("src/commonTest/kotlin/dev/jordond/filmstrip/player/contract")
      dependencies {
        implementation(kotlin("test"))
        implementation(projects.filmstripTestFixtures)
        implementation(projects.filmstripEffectsFilters)
        implementation(libs.kotest.assertions)
        implementation(libs.kotlinx.coroutines.test)
        implementation(libs.androidx.test.runner)
        implementation(libs.androidx.test.core)
        implementation(libs.media3.inspector)
      }
    }
  }
}

val playerFixtures =
  testMedia(
    name = "player",
    specs =
      listOf(
        FixtureSpec("apple_export_a", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500),
        FixtureSpec("apple_export_long", 1280, 720, 30, 12.0, 48000, 2, bitrateKbps = 6_000),
        SharedFixtures.Ntsc,
        SharedFixtures.ThreeAudio,
        SharedFixtures.SurroundMatroska,
        FixtureSpec(
          "android_export_hdr",
          1280,
          720,
          30,
          2.0,
          48000,
          2,
          bitrateKbps = 6_000,
          transfer = FixtureTransfer.Pq,
          patch = FixturePatch.Graded,
        ),
        FixtureSpec(
          "android_export_hdr_hlg",
          1280,
          720,
          30,
          2.0,
          48000,
          2,
          bitrateKbps = 6_000,
          transfer = FixtureTransfer.Hlg,
          patch = FixturePatch.Graded,
        ),
      ),
  )

tasks.withType<KotlinNativeTest>().configureEach {
  when (name) {
    "macosArm64Test" -> {
      dependsOn(playerFixtures.download)
      environment("FILMSTRIP_FIXTURES", playerFixtures.directory.absolutePath)
    }
    "iosSimulatorArm64Test" -> {
      dependsOn(playerFixtures.download)
      environment("SIMCTL_CHILD_FILMSTRIP_FIXTURES", playerFixtures.directory.absolutePath)
    }
  }
}

bootIosSimulatorForTests()

tasks.named<Test>("jvmTest") {
  usesHostFfmpeg()
  systemProperty("filmstrip.fixtures", playerFixtures.directory.absolutePath)
  dependsOn(playerFixtures.download)
}

kotlin.sourceSets.named("androidDeviceTest") {
  resources.srcDir(playerFixtures.download.map { it.outputDirectory })
}
