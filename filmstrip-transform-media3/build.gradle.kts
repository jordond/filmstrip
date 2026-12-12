import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.testmedia.AudioTrackSpec
import dev.jordond.filmstrip.convention.testmedia.FixtureAudioCodec
import dev.jordond.filmstrip.convention.testmedia.FixtureContainer
import dev.jordond.filmstrip.convention.testmedia.FixturePatch
import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.FixtureTransfer
import dev.jordond.filmstrip.convention.testmedia.FixtureVideoCodec
import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia

plugins {
  id("filmstrip.library.android")
}

androidDeviceTests()

kotlin {
  android {
    optimization {
      consumerKeepRules.publish = true
      consumerKeepRules.file("consumer-rules.pro")
    }
  }

  sourceSets {
    androidMain {
      dependencies {
        api(projects.filmstripTransform)
        implementation(libs.media3.transformer)
        implementation(libs.media3.inspector)
        implementation(libs.media3.muxer)
      }
    }

    named("androidHostTest").dependencies {
      implementation(projects.filmstripTestFixtures)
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

val exportFixtures =
  testMedia(
    name = "device",
    kept = listOf("android_export_hdr_hlg_subblack.mp4"),
    specs =
      listOf(
        FixtureSpec("android_export_a", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500),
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
        SharedFixtures.SurroundMatroska,
        SharedFixtures.ThreeAudioTs,
        SharedFixtures.JoinWide,
        SharedFixtures.JoinTall,
        SharedFixtures.JoinSquare,
        FixtureSpec("android_export_b", 480, 270, 30, 2.0, 48000, 2, bitrateKbps = 1_000, hue = 120),
        FixtureSpec("android_click", 320, 240, 30, 1.0, 48000, 2, bitrateKbps = 500, clickSeconds = 0.31),
        FixtureSpec("android_export_long", 1280, 720, 30, 12.0, 48000, 2, bitrateKbps = 6_000),
        FixtureSpec("android_export_24fps", 640, 360, 24, 2.0, 48000, 2, bitrateKbps = 1_500),
        FixtureSpec("android_export_rotated", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500, rotationDegrees = 90),
        FixtureSpec("android_export_anamorphic", 480, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500, pixelAspect = "4:3"),
        FixtureSpec(
          "android_export_anamorphic_webm",
          480,
          360,
          30,
          2.0,
          48000,
          2,
          bitrateKbps = 800,
          container = FixtureContainer.WebM,
          pixelAspect = "4:3",
          videoCodec = FixtureVideoCodec.Vp9,
          audioTracks = listOf(AudioTrackSpec(codec = FixtureAudioCodec.Opus)),
        ),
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
