plugins {
  `kotlin-dsl`
  alias(libs.plugins.spotless)
}

kotlin {
  jvmToolchain(
    libs.versions.jvmTarget
      .get()
      .toInt(),
  )
}

spotless {
  kotlin {
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath("${rootDir.parentFile}/.editorconfig")
    target("src/**/*.kt")
  }
  kotlinGradle {
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath("${rootDir.parentFile}/.editorconfig")
    target("*.gradle.kts")
  }
}

val testedPlugins: Configuration = configurations.create("testedPlugins")

dependencies {
  compileOnly(libs.bundles.logic.plugins)
  testedPlugins(libs.gradlePlugin.kotlin)

  testImplementation(kotlin("test-junit"))
  testImplementation(libs.junit)
  testImplementation(libs.kotest.assertions)
}

tasks.test {
  useJUnit()
}

tasks.pluginUnderTestMetadata {
  pluginClasspath.from(testedPlugins)
}

gradlePlugin {
  plugins {
    register("filmstripRoot") {
      id = "filmstrip.root"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.RootPlugin"
    }

    register("filmstripLibrary") {
      id = "filmstrip.library"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.LibraryPlugin"
    }

    register("filmstripBom") {
      id = "filmstrip.bom"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.BomPlugin"
    }

    register("filmstripFixtures") {
      id = "filmstrip.fixtures"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.FixturesPlugin"
    }

    register("filmstripInternal") {
      id = "filmstrip.internal"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.InternalPlugin"
    }

    register("filmstripComposeLibrary") {
      id = "filmstrip.library.compose"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.ComposeLibraryPlugin"
    }

    register("filmstripJvmLibrary") {
      id = "filmstrip.library.jvm"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.JvmLibraryPlugin"
    }

    register("filmstripAndroidLibrary") {
      id = "filmstrip.library.android"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.AndroidLibraryPlugin"
    }

    register("filmstripAppleLibrary") {
      id = "filmstrip.library.apple"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.AppleLibraryPlugin"
    }

    register("filmstripWebLibrary") {
      id = "filmstrip.library.web"
      implementationClass = "dev.jordond.filmstrip.convention.plugin.WebLibraryPlugin"
    }
  }
}
