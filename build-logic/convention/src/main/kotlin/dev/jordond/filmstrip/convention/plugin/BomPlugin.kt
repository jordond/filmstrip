package dev.jordond.filmstrip.convention.plugin

import dev.jordond.filmstrip.convention.configurePublishing
import org.gradle.api.Plugin
import org.gradle.api.Project

class BomPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    with(target.pluginManager) {
      apply("java-platform")
      apply("com.vanniktech.maven.publish.base")
    }

    target.configurePublishing()
  }
}
