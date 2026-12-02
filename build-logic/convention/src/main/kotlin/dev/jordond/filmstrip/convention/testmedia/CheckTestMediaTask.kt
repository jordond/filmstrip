package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import java.io.File

abstract class CheckTestMediaTask : DefaultTask() {
  @get:Input
  abstract val specs: ListProperty<FixtureSpec>

  @get:Internal
  abstract val fixtures: DirectoryProperty

  @TaskAction
  fun check() {
    requireEveryFixture(specs.get(), fixtures.get().asFile)
    logger.lifecycle("all ${specs.get().size} fixtures present in ${fixtures.get().asFile}")
  }
}

internal fun requireEveryFixture(
  specs: List<FixtureSpec>,
  directory: File,
) {
  val missing = specs.filterNot { directory.resolve(it.fileName).isFile }.map { it.fileName }
  if (missing.isEmpty()) return

  throw GradleException(
    "not publishing, ${missing.size} declared fixtures are missing from $directory: ${missing.joinToString(", ")}. " +
      "Generate them on a host that can, or download the published copies, then publish again.",
  )
}

internal fun requireVerifiedFixtures(
  specs: List<FixtureSpec>,
  directory: File,
  pinned: File,
  generated: File?,
) {
  val pins = if (pinned.isFile) TestMediaManifest.read(pinned).associate { it.fileName to it.sha256 } else emptyMap()
  val fresh = generated?.takeIf { it.isFile }?.let(::generatedDigests).orEmpty()

  val unverified =
    specs.mapNotNull { fixture ->
      val digest = TestMediaManifest.digestOf(directory.resolve(fixture.fileName))
      val pin = pins[fixture.fileName]
      val generate = fresh[fixture.name]
      when {
        digest == pin || digest == generate -> null
        pin == null && generate == null -> "${fixture.fileName} (not pinned and not generated)"
        else -> "${fixture.fileName} (sha256 $digest, pinned ${pin ?: "none"}, generated ${generate ?: "none"})"
      }
    }
  if (unverified.isEmpty()) return

  throw GradleException(
    "not publishing, ${unverified.size} fixtures in $directory are not the bytes that were verified: " +
      "${unverified.joinToString(", ")}. Generate them again or download the published copies, then publish again.",
  )
}

private fun generatedDigests(file: File): Map<String, String> =
  file
    .readLines()
    .filterNot { it.isBlank() || it.startsWith("#") }
    .map { line -> line.split(" ").filter { it.isNotEmpty() } }
    .associate { fields -> fields.first() to fields.last() }
