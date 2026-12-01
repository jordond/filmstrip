package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import java.io.File

/**
 * Fails when a line of a released ABI dump is gone from the current one.
 *
 * Each dump under `<module>/api` is compared with its copy under `<module>/api/released`. A module with no released
 * copies passes and says so, which is every module until the first release is recorded with `updateAbiBaseline`.
 */
abstract class AbiBaselineTask : DefaultTask() {
  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  init {
    outputs.upToDateWhen { false }
  }

  @TaskAction
  fun check() {
    val root = rootDirectory.get().asFile
    val pairs = releasedPairs(root)
    if (pairs.isEmpty()) {
      logger.lifecycle("checkAbiBaseline: no released dumps under any <module>/api/$RELEASED_DIR, nothing to compare.")
      return
    }
    val removed =
      pairs.flatMap { (released, current) ->
        val now = if (current.isFile) current.readText() else ""
        removedLines(released.readText(), now).map { "${current.relativeTo(root).path}: $it" }
      }
    if (removed.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Released ABI lines removed (${removed.size}):")
          removed.forEach { appendLine("  - $it") }
        },
      )
    }
  }
}

/**
 * Copies every current dump to its place under `<module>/api/released`, replacing the previous release.
 */
abstract class UpdateAbiBaselineTask : DefaultTask() {
  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  init {
    outputs.upToDateWhen { false }
  }

  @TaskAction
  fun update() {
    val root = rootDirectory.get().asFile
    abiDumps(root).forEach { dump ->
      val api = dump.apiDirectory()
      val released = File(File(api, RELEASED_DIR), dump.relativeTo(api).path)
      released.parentFile.mkdirs()
      dump.copyTo(released, overwrite = true)
    }
  }
}

private fun File.apiDirectory(): File = generateSequence(parentFile) { it.parentFile }.first { it.name == "api" }

/**
 * Each released dump under [root] paired with the current dump at the same path outside `released`.
 */
internal fun releasedPairs(root: File): List<Pair<File, File>> =
  root
    .listFiles()
    .orEmpty()
    .map { File(File(it, "api"), RELEASED_DIR) }
    .filter(File::isDirectory)
    .flatMap { released ->
      released
        .walkTopDown()
        .filter { it.isFile && it.name.endsWith(".api") }
        .map { it to File(released.parentFile, it.relativeTo(released).path) }
        .toList()
    }.sortedBy { it.first.path }

/**
 * The lines of [released] that [current] no longer has.
 *
 * A klib line compares whole, so one that lost a `= ...` counts as removed. A JVM member compares under its class with
 * the `synthetic` modifier left out on both sides, so a member kept as a hidden overload still counts as present.
 */
internal fun removedLines(
  released: String,
  current: String,
): List<String> =
  if (isKlibDump(released)) {
    (klibDeclarations(released) - klibDeclarations(current)).sorted()
  } else {
    (jvmMembers(released) - jvmMembers(current)).sorted()
  }

private fun jvmMembers(dump: String): Set<String> =
  jvmClasses(dump)
    .flatMap { (owner, members) ->
      listOf(owner) + members.map { "$owner: ${it.replace(" synthetic ", " ")}" }
    }.toSet()

/**
 * Registers `checkAbiBaseline` and `updateAbiBaseline` on the root project.
 */
fun Project.configureAbiBaseline() {
  tasks.register<AbiBaselineTask>("checkAbiBaseline") {
    group = "verification"
    description = "Verifies no line of a released ABI dump is gone."
    rootDirectory.set(layout.projectDirectory)
  }
  tasks.register<UpdateAbiBaselineTask>("updateAbiBaseline") {
    group = "verification"
    description = "Records the current ABI dumps as the released ones."
    rootDirectory.set(layout.projectDirectory)
  }
}
