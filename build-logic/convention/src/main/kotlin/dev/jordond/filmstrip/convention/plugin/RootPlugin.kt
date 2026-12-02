package dev.jordond.filmstrip.convention.plugin

import dev.jordond.filmstrip.convention.configureArchitectureGuards
import dev.jordond.filmstrip.convention.configureBuildLogicSpotless
import dev.jordond.filmstrip.convention.configureClosedInterfacesCheck
import dev.jordond.filmstrip.convention.configureCompileTests
import dev.jordond.filmstrip.convention.configureComposeUiTestCheck
import dev.jordond.filmstrip.convention.configureIosTestModules
import dev.jordond.filmstrip.convention.configureKDocWidthCheck
import dev.jordond.filmstrip.convention.configureModuleGraph
import dev.jordond.filmstrip.convention.configureNoMatchingTestsCheck
import dev.jordond.filmstrip.convention.configurePublishedModulesCheck
import dev.jordond.filmstrip.convention.configureSpotless
import dev.jordond.filmstrip.convention.configureTestLanes
import dev.jordond.filmstrip.convention.configureYarnResolutions
import org.gradle.api.Plugin
import org.gradle.api.Project

class RootPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    target.configureSpotless()
    target.configureBuildLogicSpotless()
    target.configureArchitectureGuards()
    target.configurePublishedModulesCheck()
    target.configureClosedInterfacesCheck()
    target.configureYarnResolutions()

    target.allprojects {
      configureComposeUiTestCheck()
      configureTestLanes()
      configureCompileTests()
      configureIosTestModules()
      configureModuleGraph()
      configureKDocWidthCheck()
      configureNoMatchingTestsCheck()
    }
  }
}
