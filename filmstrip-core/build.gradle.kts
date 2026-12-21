import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.pureTests
import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia

plugins {
  id("filmstrip.library")
}

androidDeviceTests()
pureTests()

val generateVersionFile =
  tasks.register("generateVersionFile") {
    description = "Create the objects holding the version for diagnostics and the registrar version check"
    val version = providers.gradleProperty("VERSION_NAME")
    val output = layout.buildDirectory.dir("generated/version")

    inputs.property("version", version)
    outputs.dir(output)

    doLast {
      val name = version.get()
      val file = output.get().asFile.resolve("dev/jordond/filmstrip/FilmstripVersion.kt")
      file.parentFile.mkdirs()
      file.writeText(
        """
        package dev.jordond.filmstrip

        /**
         * The version of filmstrip this build was compiled from.
         */
        public object FilmstripVersion {
          /**
           * The published version, or `0.0.0-local` on a build that is not a release.
           */
          public val name: String = "$name"
        }

        /**
         * The version of filmstrip as a constant, copied into every module that reads it when that module compiles.
         *
         * A registrar returns it so a builder can compare the version the registrar was built against with the core
         * it runs on.
         */
        @InternalFilmstripApi
        public object FilmstripBuild {
          /**
           * The published version, the same text as [FilmstripVersion.name] on the build that compiled the reader.
           */
          public const val COMPILED_VERSION: String = "$name"
        }

        """.trimIndent(),
      )
    }
  }

kotlin {
  sourceSets {
    val filesMain = create("filesMain") { dependsOn(commonMain.get()) }
    val filesTest = create("filesTest") { dependsOn(commonTest.get()) }
    listOf("jvmMain", "androidMain", "appleMain").forEach { named(it) { dependsOn(filesMain) } }
    listOf("jvmTest", "appleTest").forEach { named(it) { dependsOn(filesTest) } }

    commonTest {
      kotlin.srcDir("../filmstrip-test-fixtures/src/primedAudio/kotlin")
      kotlin.srcDir("../filmstrip-test-fixtures/src/animatedPictures/kotlin")
      kotlin.srcDir("../filmstrip-test-fixtures/src/webmAlpha/kotlin")
    }

    val imageProbeTest = create("imageProbeTest") { dependsOn(commonTest.get()) }
    listOf("jvmTest", "macosArm64Test", "jsTest").forEach { named(it) { dependsOn(imageProbeTest) } }

    commonMain {
      kotlin.srcDir(generateVersionFile)

      dependencies {
        api(libs.kotlinx.coroutines.core)
        implementation(libs.kotlinx.io.core)
        api(libs.compose.annotation)
      }
    }

    androidMain {
      dependencies {
        api(libs.kotlinx.coroutines.android)
        api(libs.media3.common)
        api(libs.media3.effect)
        implementation(libs.androidx.startup)
      }
    }

    named("androidDeviceTest") {
      kotlin.srcDir("src/commonTest/kotlin/dev/jordond/filmstrip/media/probe")
      kotlin.srcDir("../filmstrip-test-fixtures/src/primedAudio/kotlin")
      dependencies {
        implementation(kotlin("test"))
        implementation(libs.kotest.assertions)
        implementation(libs.kotlinx.coroutines.test)
        implementation(libs.androidx.test.runner)
      }
    }
  }
}

val coreFixtures =
  testMedia(
    name = "core",
    specs =
      listOf(
        SharedFixtures.ThreeAudio,
        SharedFixtures.ThreeAudioMatroska,
        SharedFixtures.ThreeAudioTs,
        SharedFixtures.HevcOpusMatroska,
        SharedFixtures.H264FlacMatroska,
        SharedFixtures.Vp9OpusWebm,
        SharedFixtures.Vp9Aac,
        SharedFixtures.NtscBframesTs,
        SharedFixtures.VorbisAacMatroska,
        SharedFixtures.AudioCodecsMatroska,
        SharedFixtures.Pcm96kMatroska,
        SharedFixtures.Mpeg4AacMatroska,
        SharedFixtures.Av1OpusMatroska,
        SharedFixtures.RotatedMatroska,
        SharedFixtures.RotatedMp4,
      ),
  )

tasks.named<Test>("jvmTest") {
  systemProperty("filmstrip.fixtures", coreFixtures.directory.absolutePath)
  dependsOn(coreFixtures.download)
}
