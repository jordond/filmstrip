import dev.jordond.filmstrip.convention.androidDeviceTests

plugins {
  id("filmstrip.library.compose")
}

androidDeviceTests()

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.filmstripCompose)
      api(projects.filmstripEffects)

      api(libs.compose.runtime)
      api(libs.compose.ui)
      api(libs.compose.foundation)
      implementation(libs.compose.ui.tooling.preview)
    }

    jvmTest {
      kotlin.srcDir("src/composeUiTest/kotlin")
      dependencies {
        implementation(compose.desktop.currentOs)
        implementation(libs.compose.ui.test)
        implementation(libs.kotlinx.coroutines.test)
      }
    }

    named("androidDeviceTest") {
      kotlin.srcDir("src/composeUiTest/kotlin")
      dependencies {
        implementation(kotlin("test"))
        implementation(libs.kotest.assertions)
        implementation(libs.kotlinx.coroutines.test)
        implementation(libs.androidx.test.runner)
        implementation(libs.androidx.activity.compose)
        implementation(libs.compose.ui.test)
        implementation(libs.androidx.test.espresso)
      }
    }
  }
}

dependencies {
  androidRuntimeClasspath(libs.compose.ui.tooling)
}

tasks.matching { it.name == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }.configureEach {
  enabled = false
}
