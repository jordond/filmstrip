package dev.jordond.filmstrip.convention

import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension

internal fun Project.configureComposeCompiler() {
  extensions.configure<ComposeCompilerGradlePluginExtension> {
    if (providers.gradleProperty("composeMetrics").isPresent) {
      reportsDestination.set(layout.buildDirectory.dir("compose-reports"))
      metricsDestination.set(layout.buildDirectory.dir("compose-metrics"))
    }
  }
}
