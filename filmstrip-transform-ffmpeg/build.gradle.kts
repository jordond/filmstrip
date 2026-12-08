import dev.jordond.filmstrip.convention.testmedia.AudioTrackSpec
import dev.jordond.filmstrip.convention.testmedia.FixturePatch
import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.FixtureTransfer
import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia
import dev.jordond.filmstrip.convention.usesHostFfmpeg
import dev.jordond.filmstrip.convention.usesHostFfmpegTools

plugins {
  id("filmstrip.library.jvm")
}

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.filmstripCore)
      api(projects.filmstripEffects)
      api(projects.filmstripTransform)
      implementation(libs.kotlinx.io.core)
    }

    jvmTest.dependencies {
      implementation(projects.filmstripTestFixtures)
      implementation(projects.filmstripEffectsFilters)
    }
  }
}

val exportFixtures =
  testMedia(
    name = "export",
    specs =
      listOf(
        FixtureSpec("export_landscape", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500),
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
        SharedFixtures.HevcOpusMatroska,
        SharedFixtures.H264FlacMatroska,
        SharedFixtures.Vp9OpusWebm,
        SharedFixtures.Vp9Aac,
        SharedFixtures.NtscBframesTs,
        SharedFixtures.VorbisAacMatroska,
        FixtureSpec("export_portrait", 480, 640, 30, 2.0, 48000, 2, bitrateKbps = 1_500, hue = 120),
        FixtureSpec("export_long", 1280, 720, 30, 12.0, 48000, 2, bitrateKbps = 6_000, hue = 240),
        SharedFixtures.ExportHdr,
        FixtureSpec(
          "export_hdr_hlg",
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

tasks.register<JavaExec>("checkFfmpegTestToolchain") {
  description = "Fails when this host's ffmpeg cannot run the ffmpeg tests, naming why."
  val test = kotlin.jvm().compilations.getByName("test")
  classpath = files(test.output.allOutputs, test.runtimeDependencyFiles)
  mainClass.set("dev.jordond.filmstrip.ffmpeg.support.ToolchainGateKt")
  javaLauncher.set(tasks.named<Test>("jvmTest").flatMap { it.javaLauncher })
  usesHostFfmpegTools()
}

tasks.named<Test>("jvmTest") {
  usesHostFfmpeg()
  systemProperty("filmstrip.fixtures", exportFixtures.directory.absolutePath)
  systemProperty("java.awt.headless", "true")
  dependsOn(exportFixtures.download)
}
