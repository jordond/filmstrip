import dev.jordond.filmstrip.convention.pureTests

plugins {
  id("filmstrip.fixtures")
}

pureTests()

kotlin {
  sourceSets {
    commonMain {
      kotlin.srcDir("src/primedAudio/kotlin")
      kotlin.srcDir("src/animatedPictures/kotlin")
      kotlin.srcDir("src/webmAlpha/kotlin")
    }

    commonMain.dependencies {
      api(projects.filmstripCore)
      implementation(kotlin("test"))
    }

    androidMain.dependencies {
      compileOnly(libs.junit)
      implementation(libs.media3.common)
      compileOnly(libs.media3.inspector)
      compileOnly(libs.media3.inspector.frame)
      compileOnly(libs.androidx.test.runner)
    }
  }
}
