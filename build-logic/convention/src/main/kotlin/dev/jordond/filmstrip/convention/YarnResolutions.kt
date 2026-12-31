package dev.jordond.filmstrip.convention

import org.gradle.api.Project
import org.gradle.kotlin.dsl.the
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension

internal fun Project.configureYarnResolutions() {
  plugins.withType<YarnPlugin> {
    the<YarnRootExtension>().apply {
      resolution("**/mocha/diff", "8.0.4")
      resolution("**/mocha/glob", "15.0.14")
      resolution("**/mocha/minimatch", "11.0.25")
      resolution("**/mocha/serialize-javascript", "7.1.6")
      resolution("**/karma-webpack/minimatch", "11.0.25")
    }
  }
}
