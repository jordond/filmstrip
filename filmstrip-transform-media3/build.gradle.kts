import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.testmedia.AudioTrackSpec
import dev.jordond.filmstrip.convention.testmedia.FixturePatch
import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.FixtureTransfer
import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia

plugins {
  id("filmstrip.library.android")
}

androidDeviceTests()

kotlin {
  sourceSets {
    androidMain {
      dependencies {
        api(projects.filmstripTransform)
        implementation(libs.media3.transformer)
        implementation(libs.media3.inspector)
      }
    }

    named("androidDeviceTest").dependencies {
      implementation(kotlin("test"))
      implementation(projects.filmstripTestFixtures)
      implementation(projects.filmstripEffectsFilters)
      implementation(libs.media3.inspector.frame)
      implementation(libs.media3.muxer)
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.androidx.test.runner)
      implementation(libs.androidx.test.core)
      implementation(libs.kotest.assertions)
    }
  }
}

// The clips the device test encodes, downloaded into the device-test source set's resources so they
// ride into the test APK. No ffmpeg is needed on the build host.
val exportFixtures =
  testMedia(
    name = "device",
    specs =
      listOf(
        FixtureSpec("android_export_a", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500),
        // A bed to mix under the others. Its tone is the one frequency no other fixture carries,
        // so a test measuring the mix can say which source a level belongs to.
        FixtureSpec(
          "tone_bed_880",
          320,
          240,
          30,
          3.0,
          48000,
          2,
          bitrateKbps = 500,
          audioTracks = listOf(AudioTrackSpec(toneHz = 880)),
        ),
        SharedFixtures.Ntsc,
        SharedFixtures.ThreeAudio,
        SharedFixtures.ThreeAudioGapped,
        SharedFixtures.ThreeAudioMatroska,
        SharedFixtures.ThreeAudioTs,
        SharedFixtures.JoinWide,
        SharedFixtures.JoinTall,
        SharedFixtures.JoinSquare,
        FixtureSpec("android_export_b", 480, 270, 30, 2.0, 48000, 2, bitrateKbps = 1_000, hue = 120),
        // Silence with one click partway into an AAC access unit, so a test can find where a source frame landed.
        FixtureSpec("android_click", 320, 240, 30, 1.0, 48000, 2, bitrateKbps = 500, clickSeconds = 0.31),
        // Long enough that there is still an export running when the collector is cancelled. A
        // phone encodes two seconds of 240p in about as long as it takes to ask it to stop.
        FixtureSpec("android_export_long", 1280, 720, 30, 12.0, 48000, 2, bitrateKbps = 6_000),
        // Not thirty, so an export that silently retimes to the default rate shows up.
        FixtureSpec("android_export_24fps", 640, 360, 24, 2.0, 48000, 2, bitrateKbps = 1_500),
        // Landscape frames with a quarter turn in the container, the shape a phone camera writes
        // for a portrait recording. Coded size and display size disagree, which is the only way to
        // see whether an export bakes the rotation or passes it along.
        FixtureSpec("android_export_rotated", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500, rotationDegrees = 90),
        // Ten-bit BT.2020 PQ, which is the only way to find out what the HDR branch does.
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

kotlin.sourceSets.named("androidDeviceTest") {
  resources.srcDir(exportFixtures.download.map { it.outputDirectory })
}
