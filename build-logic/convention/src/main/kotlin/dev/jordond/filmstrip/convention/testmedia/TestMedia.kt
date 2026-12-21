package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.Project
import org.gradle.api.tasks.TaskProvider
import java.io.File

class TestMedia(
  val download: TaskProvider<DownloadTestMediaTask>,
  val generate: TaskProvider<GenerateTestMediaTask>,
  val publish: TaskProvider<PublishTestMediaTask>,
  val directory: File,
)

fun Project.testMedia(
  name: String,
  specs: List<FixtureSpec>,
  kept: List<String> = emptyList(),
): TestMedia {
  val directory =
    layout.buildDirectory
      .dir("test-fixtures")
      .get()
      .asFile
  val manifestFile = layout.projectDirectory.file(TestMediaManifest.FILE_NAME).asFile
  val capitalised = name.replaceFirstChar { it.uppercase() }

  val generate =
    tasks.register("generate${capitalised}TestMedia", GenerateTestMediaTask::class.java) {
      group = TASK_GROUP
      description = "Encodes the $name fixtures with host ffmpeg. Only needed to change one."
      this.specs.set(specs)
      build.set(providers.of(FixtureBuildSource::class.java) {})
      outputDirectory.set(directory)
      manifest.set(layout.buildDirectory.file("test-fixtures/fixtures.txt"))
    }

  val download =
    tasks.register("download${capitalised}TestMedia", DownloadTestMediaTask::class.java) {
      group = TASK_GROUP
      description = "Fetches the published $name fixtures."
      manifest.set(manifestFile)
      outputDirectory.set(directory)
      cacheDirectory.set(gradle.gradleUserHomeDir.resolve("filmstrip/test-media"))
      baseUrl.set(TestMediaManifest.HOST)
    }

  val check =
    tasks.register("check${capitalised}TestMedia", CheckTestMediaTask::class.java) {
      group = TASK_GROUP
      description = "Fails when any declared $name fixture is missing from the fixture directory."
      mustRunAfter(generate, download)
      this.specs.set(specs)
      fixtures.set(directory)
    }

  val publish =
    tasks.register("publish${capitalised}TestMedia", PublishTestMediaTask::class.java) {
      group = TASK_GROUP
      description = "Publishes the $name fixtures and writes the manifest that pins them."
      dependsOn(generate, check)
      this.specs.set(specs)
      this.kept.set(kept)
      fixtures.set(directory)
      manifest.set(manifestFile)
      generated.set(generate.flatMap { it.manifest })
      repin.set(providers.gradleProperty("repinFixtures").map { it != "false" }.orElse(false))
    }

  val checkWrangler =
    tasks.register("check${capitalised}Wrangler", CheckWranglerTask::class.java) {
      group = TASK_GROUP
      description = "Fails when publishing $name fixtures could not reach wrangler."
      noUpload.set(publish.flatMap { it.noUpload })
      searchPath.set(providers.environmentVariable("PATH").orElse(""))
    }
  publish.configure { dependsOn(checkWrangler) }
  generate.configure { mustRunAfter(checkWrangler) }

  return TestMedia(download, generate, publish, directory)
}

private const val TASK_GROUP = "test media"
