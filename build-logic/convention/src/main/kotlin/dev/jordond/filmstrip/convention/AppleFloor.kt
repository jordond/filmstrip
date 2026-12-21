package dev.jordond.filmstrip.convention

import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

internal const val IOS_FLOOR = "16.0"

internal fun Project.configureIosFloor() {
  pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    extensions.configure<KotlinMultiplatformExtension> {
      targets.withType(KotlinNativeTarget::class.java).configureEach {
        if (konanTarget.family == Family.IOS) {
          compilerOptions {
            freeCompilerArgs.add("-Xoverride-konan-properties=osVersionMin.${konanTarget.name}=$IOS_FLOOR")
          }
        }
      }
    }
  }
}
