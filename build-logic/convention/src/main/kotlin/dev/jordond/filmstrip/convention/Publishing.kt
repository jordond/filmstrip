package dev.jordond.filmstrip.convention

import com.vanniktech.maven.publish.MavenPublishBaseExtension
import org.gradle.api.Project
import org.gradle.api.publish.maven.MavenPomLicenseSpec
import org.gradle.kotlin.dsl.configure

/**
 * POM metadata for every published module, in Kotlin rather than `POM_*` properties.
 *
 * Coordinates come from the Gradle project name, so `:filmstrip-core` publishes as
 * `dev.jordond.filmstrip:filmstrip-core`. The version comes from `VERSION_NAME`, which a release
 * overrides with `ORG_GRADLE_PROJECT_VERSION_NAME`.
 *
 * A release is signed. The local version in `gradle.properties` is not, so `publishToMavenLocal` needs no key.
 *
 * A multiplatform module also takes `:filmstrip-bom` as a platform in `commonMain`, so its metadata asks for the
 * BOM at its own version and Gradle lifts every filmstrip artifact on a classpath to the highest one asked for.
 */
internal fun Project.configurePublishing(license: (MavenPomLicenseSpec.() -> Unit)? = null) {
  val repo = "https://github.com/jordond/filmstrip"
  pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    dependencies.add("commonMainApi", dependencies.platform(project(BOM_PATH)))
  }
  extensions.configure<MavenPublishBaseExtension> {
    coordinates(groupId = version("group"), artifactId = name)
    publishToMavenCentral(automaticRelease = true)
    if (providers.gradleProperty("VERSION_NAME").get() != LOCAL_VERSION) signAllPublications()

    pom {
      name.set(this@configurePublishing.name)
      description.set("A Kotlin Multiplatform video encoding and editing library.")
      inceptionYear.set("2026")
      url.set(repo)

      licenses {
        if (license == null) {
          license {
            name.set("MIT License")
            url.set("$repo/blob/main/LICENSE")
            distribution.set("repo")
          }
        } else {
          license(this@licenses)
        }
      }

      developers {
        developer {
          id.set("jordond")
          name.set("Jordon de Hoog")
          url.set("https://github.com/jordond")
        }
      }

      scm {
        url.set(repo)
        connection.set("scm:git:git://github.com/jordond/filmstrip.git")
        developerConnection.set("scm:git:ssh://git@github.com/jordond/filmstrip.git")
      }
    }
  }
}

private const val LOCAL_VERSION = "0.0.0-local"

internal const val BOM_PATH = ":filmstrip-bom"
