import dev.jordond.filmstrip.convention.androidDeviceTests
import dev.jordond.filmstrip.convention.bootIosSimulatorForTests
import dev.jordond.filmstrip.convention.pureTests

plugins {
  id("filmstrip.library")
}

androidDeviceTests()
pureTests()

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.filmstripCore)
    }

    commonTest.dependencies {
      implementation(projects.filmstripTestFixtures)
    }

    androidMain {
      dependencies {
        implementation(libs.androidx.core)
      }
    }

    named("androidHostTest").dependencies {
      implementation(projects.filmstripTestFixtures)
    }

    val appleHardwareTest = create("appleHardwareTest") { dependsOn(getByName("appleTest")) }
    macosArm64Test.get().dependsOn(appleHardwareTest)
    iosArm64Test.get().dependsOn(appleHardwareTest)

    named("androidDeviceTest").dependencies {
      implementation(kotlin("test"))
      implementation(libs.androidx.test.runner)
      implementation(projects.filmstripTestFixtures)
      implementation(libs.kotest.assertions)
    }
  }
}

bootIosSimulatorForTests()

tasks.named<Test>("jvmTest") {
  systemProperty("java.awt.headless", "true")
}
