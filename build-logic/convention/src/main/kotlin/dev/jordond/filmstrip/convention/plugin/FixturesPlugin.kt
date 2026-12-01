package dev.jordond.filmstrip.convention.plugin

import dev.jordond.filmstrip.convention.configureFilmstripLibrary
import dev.jordond.filmstrip.convention.configureSpotless
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Builds a library module on every target that is never published.
 *
 * It matches `filmstrip.library` without API docs, a Maven publication or an ABI dump. It holds code only
 * filmstrip's own tests read.
 */
class FixturesPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    with(target.pluginManager) {
      apply("org.jetbrains.kotlin.multiplatform")
      apply("com.android.kotlin.multiplatform.library")
      apply("dev.drewhamilton.poko")
      apply("org.jetbrains.kotlinx.kover")
    }

    target.configureSpotless()
    target.configureFilmstripLibrary(macOs = true, web = true, jvm = true, published = false)
  }
}
