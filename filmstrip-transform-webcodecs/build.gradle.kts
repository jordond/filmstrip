import dev.jordond.filmstrip.convention.testmedia.SharedFixtures
import dev.jordond.filmstrip.convention.testmedia.testMedia

plugins {
  id("filmstrip.library.web")
}

// The ffmpeg-written clips a browser test reads, served beside the test bundle as test resources.
val browserFixtures =
  testMedia(
    name = "browser",
    specs =
      listOf(
        SharedFixtures.Ntsc,
        SharedFixtures.ThreeAudio,
        SharedFixtures.ThreeAudioGapped,
        SharedFixtures.ThreeAudioMatroska,
        SharedFixtures.ThreeAudioTs,
        SharedFixtures.JoinWide,
        SharedFixtures.JoinTall,
        SharedFixtures.JoinSquare,
        SharedFixtures.ExportHdr,
      ),
  )

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.filmstripCore)
      api(projects.filmstripEffects)
      api(projects.filmstripTransform)
      implementation(npm("mediabunny", "1.66.5"))
    }

    commonTest {
      resources.srcDir(browserFixtures.directory)
      dependencies {
        implementation(projects.filmstripTestFixtures)
        implementation(projects.filmstripEffectsFilters)
      }
    }
  }
}

tasks.matching { it.name.endsWith("TestProcessResources") }.configureEach { dependsOn(browserFixtures.download) }
