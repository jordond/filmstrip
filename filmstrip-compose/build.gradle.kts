import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.bootIosSimulatorForTests
import dev.jordond.filmstrip.convention.testmedia.FixtureSpec
import dev.jordond.filmstrip.convention.testmedia.testMedia
import dev.jordond.filmstrip.convention.usesHostFfmpeg

plugins {
  id("filmstrip.library.compose")
}

androidDeviceTests()

kotlin {
  wasmJs { binaries.executable() }

  sourceSets {
    create("skiaMain") {
      dependsOn(commonMain.get())
      jvmMain.get().dependsOn(this)
      webMain.get().dependsOn(this)
      iosMain.get().dependsOn(this)
    }

    commonMain.dependencies {
      api(projects.filmstripCore)
      api(projects.filmstripEffects)
      api(projects.filmstripPlayer)

      api(libs.compose.runtime)
      api(libs.compose.ui)
      implementation(libs.compose.foundation)
    }

    val composeUiTest =
      create("composeUiTest") {
        dependsOn(commonTest.get())
        dependencies {
          implementation(libs.compose.ui.test)
          implementation(projects.filmstripTesting)
        }
      }
    jvmTest.get().dependsOn(composeUiTest)
    iosTest.get().dependsOn(composeUiTest)
    wasmJsTest.get().dependsOn(composeUiTest)

    jvmTest.dependencies {
      implementation(compose.desktop.currentOs)
      implementation(projects.filmstripTesting)
      implementation(projects.filmstripTransformFfmpeg)
      implementation(libs.compose.ui.test)
    }

    iosTest.dependencies {
      implementation(libs.compose.ui.test)
    }

    named("androidDeviceTest") {
      kotlin.srcDir("src/commonTest/kotlin")
      kotlin.srcDir("src/composeUiTest/kotlin")
      dependencies {
        implementation(kotlin("test"))
        implementation(libs.kotest.assertions)
        implementation(projects.filmstripTestFixtures)
        implementation(projects.filmstripTesting)
        implementation(libs.androidx.test.runner)
        implementation(libs.androidx.activity.compose)
        implementation(libs.compose.ui.test)
        implementation(libs.androidx.test.espresso)
      }
    }
  }
}

bootIosSimulatorForTests()

tasks.named<Test>("jvmTest") {
  usesHostFfmpeg()
}

val surfaceFixtures =
  testMedia(
    name = "surface",
    specs = listOf(FixtureSpec("android_export_a", 640, 360, 30, 2.0, 48000, 2, bitrateKbps = 1_500)),
  )

kotlin.sourceSets.named("androidDeviceTest") {
  resources.srcDir(surfaceFixtures.download.map { it.outputDirectory })
}

tasks.matching { it.name == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }.configureEach {
  enabled = false
}
