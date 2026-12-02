import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
  id("filmstrip.internal")
  alias(libs.plugins.multiplatform)
}

kotlin {
  jvmToolchain(
    libs.versions.jvmTarget
      .get()
      .toInt(),
  )

  jvm {
    compilerOptions {
      apiVersion.set(KotlinVersion.KOTLIN_2_2)
      languageVersion.set(KotlinVersion.KOTLIN_2_2)
    }
  }

  sourceSets {
    jvmMain.dependencies {
      compileOnly("org.jetbrains.dokka:dokka-core:${libs.versions.dokka.get()}")
      compileOnly("org.jetbrains.dokka:dokka-base:${libs.versions.dokka.get()}")
    }
  }
}
