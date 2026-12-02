package dev.jordond.filmstrip.convention.plugin

import dev.jordond.filmstrip.convention.configurePublishing
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Builds `filmstrip-bom`, a Java platform that pins every published filmstrip artifact to its own version.
 *
 * The root project adds one constraint per published module, so the BOM keeps no list of its own.
 */
class BomPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    with(target.pluginManager) {
      apply("java-platform")
      apply("com.vanniktech.maven.publish")
    }

    target.configurePublishing()
  }
}
