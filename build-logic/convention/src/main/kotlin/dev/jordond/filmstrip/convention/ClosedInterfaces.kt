package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

/**
 * The interfaces a consumer only calls, by name, mapped to the file under the root project that declares each.
 */
val CLOSED_INTERFACES: Map<String, String> =
  mapOf(
    "Filmstrip" to "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/Filmstrip.kt",
    "FrameRenderer" to "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/still/FrameRenderer.kt",
    "PreviewFactory" to "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/player/PreviewFactory.kt",
    "VideoPlayer" to "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/player/VideoPlayer.kt",
    "PlayerTransport" to "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/player/PlayerTransport.kt",
    "PreviewFrameReadback" to
      "filmstrip-core/src/commonMain/kotlin/dev/jordond/filmstrip/player/PreviewFrameReadback.kt",
    "TimelineOverlayScope" to
      "filmstrip-compose-ui/src/commonMain/kotlin/dev/jordond/filmstrip/compose/ui/TimelineOverlayScope.kt",
    "VideoStageScope" to
      "filmstrip-compose-ui/src/commonMain/kotlin/dev/jordond/filmstrip/compose/ui/VideoStageScope.kt",
    "ShareLauncher" to
      "filmstrip-io-filekit-compose/src/commonMain/kotlin/dev/jordond/filmstrip/filekit/compose/Share.kt",
  )

private const val MARKER = "@SubclassOptInRequired(FilmstripImplementation::class)"

/**
 * Says what is wrong with how [source] declares the interface [name], or null when it is closed.
 *
 * A closed interface is declared `public interface`, not `fun interface`, and carries [MARKER] in the annotations
 * directly above it.
 */
fun closedInterfaceProblem(
  name: String,
  source: String,
): String? {
  val lines = source.lines()
  val declaration =
    lines.indexOfFirst { Regex("""^public (fun )?interface $name\b""").containsMatchIn(it) }
  if (declaration < 0) return "$name is not declared"
  if (lines[declaration].startsWith("public fun interface")) return "$name is a fun interface"
  val annotations = lines.subList(0, declaration).takeLastWhile { it.startsWith("@") }
  return if (annotations.any { it == MARKER }) null else "$name is missing $MARKER"
}

/**
 * Fails when one of [interfaces] is not closed, naming each one and why.
 */
@CacheableTask
abstract class ClosedInterfacesTask : DefaultTask() {
  @get:Input
  abstract val interfaces: MapProperty<String, String>

  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: ConfigurableFileCollection

  @TaskAction
  fun check() {
    val root = rootDirectory.get().asFile
    val problems =
      interfaces.get().mapNotNull { (name, path) ->
        val file = root.resolve(path)
        if (file.isFile) closedInterfaceProblem(name, file.readText()) else "$name: $path does not exist"
      }
    if (problems.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Interfaces a consumer only calls must stay closed (${problems.size}):")
          problems.forEach { appendLine("  $it") }
        },
      )
    }
  }
}

/**
 * Registers `checkClosedInterfaces` on the root project over [CLOSED_INTERFACES] and hangs it off `check`.
 */
fun Project.configureClosedInterfacesCheck(interfaces: Map<String, String> = CLOSED_INTERFACES) {
  val task =
    tasks.register<ClosedInterfacesTask>("checkClosedInterfaces") {
      group = "verification"
      description = "Verifies every interface a consumer only calls needs an opt-in to implement."
      this.interfaces.set(interfaces)
      rootDirectory.set(layout.projectDirectory)
      sources.from(interfaces.values.map { layout.projectDirectory.file(it) })
    }

  pluginManager.withPlugin("base") { tasks.named("check") { dependsOn(task) } }
}
