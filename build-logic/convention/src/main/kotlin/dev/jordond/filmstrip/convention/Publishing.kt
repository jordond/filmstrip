package dev.jordond.filmstrip.convention

import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import org.gradle.api.Project
import org.gradle.api.publish.maven.MavenPomLicenseSpec
import org.gradle.kotlin.dsl.configure

internal fun Project.configurePublishing(license: (MavenPomLicenseSpec.() -> Unit)? = null) {
  val repo = "https://github.com/jordond/filmstrip"
  val versionName = providers.gradleProperty("VERSION_NAME").get()
  group = version("group")
  version = versionName
  pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    dependencies.add("commonMainApi", dependencies.platform(project(BOM_PATH)))
  }
  extensions.configure<MavenPublishBaseExtension> {
    coordinates(groupId = group.toString(), artifactId = name, version = versionName)
    configureBasedOnAppliedPlugins(javadocJar = JavadocJar.Empty())
    publishToMavenCentral(automaticRelease = true)
    if (versionName != LOCAL_VERSION) signAllPublications()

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
