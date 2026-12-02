package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

private const val PUBLISH_PLUGIN = "com.vanniktech.maven.publish"

/**
 * Docs pages whose module tables must list every published artifact and nothing else, relative to the root.
 */
val PUBLISHED_MODULE_TABLES: List<String> =
  listOf(
    "website/src/content/docs/start/installation.mdx",
    "website/src/content/docs/reference/targets.mdx",
  )

/**
 * The names a docs page lists in its module tables.
 *
 * A name counts when it is the first backticked text in a table row and starts with `filmstrip`. Backticked names in
 * prose or later cells are not read.
 */
internal fun documentedArtifacts(mdx: String): Set<String> =
  mdx
    .lineSequence()
    .mapNotNull { TABLE_ROW.find(it)?.groupValues?.get(1) }
    .toSet()

private val TABLE_ROW = Regex("""^\|\s*`(filmstrip[\w-]*)`\s*\|""")

/**
 * What a list of artifacts gets wrong against the published set.
 *
 * [missing] holds published names the list leaves out, and [extra] holds listed names that are not published.
 */
internal data class Drift(
  val missing: Set<String>,
  val extra: Set<String>,
) {
  val isEmpty: Boolean get() = missing.isEmpty() && extra.isEmpty()
}

/**
 * Compares the [documented] names against the [published] ones.
 */
internal fun publishedDrift(
  published: Set<String>,
  documented: Set<String>,
): Drift = Drift(missing = published - documented, extra = documented - published)

/**
 * Compares the BOM's [constrained] names against the [published] ones.
 *
 * Every published artifact but the BOM itself must be constrained, and nothing else.
 */
internal fun bomDrift(
  published: Set<String>,
  constrained: Set<String>,
): Drift = publishedDrift(published - BOM_PATH.removePrefix(":"), constrained)

/**
 * Fails when a docs table or the BOM lists an artifact filmstrip does not publish, or misses one it does.
 *
 * The published set is every project that applies the Maven publish plugin.
 */
abstract class CheckPublishedModulesTask : DefaultTask() {
  @get:Input
  abstract val published: SetProperty<String>

  @get:Input
  abstract val constrained: SetProperty<String>

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val tables: ConfigurableFileCollection

  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  @TaskAction
  fun check() {
    val names = published.get()
    val problems =
      tables.files.sortedBy { it.path }.flatMap { file ->
        val path = file.relativeTo(rootDirectory.get().asFile).path
        val drift = publishedDrift(names, documentedArtifacts(file.readText()))
        drift.missing.sorted().map { "$path: missing $it" } +
          drift.extra.sorted().map { "$path: lists unpublished $it" }
      } +
        bomDrift(names, constrained.get()).let { drift ->
          drift.missing.sorted().map { "filmstrip-bom: no constraint on $it" } +
            drift.extra.sorted().map { "filmstrip-bom: constrains unpublished $it" }
        }

    if (problems.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Module lists out of step with the ${names.size} published artifacts:")
          problems.forEach { appendLine("  - $it") }
        },
      )
    }
  }
}

/**
 * Registers `checkPublishedModules` on the root, run by `check`, and gives `filmstrip-bom` its constraints.
 *
 * The published set is collected from every subproject that applies the Maven publish plugin, so no list of names is
 * kept by hand. Each one but the BOM becomes an `api` constraint on the BOM.
 */
fun Project.configurePublishedModulesCheck() {
  val names = sortedSetOf<String>()
  val bom = project(BOM_PATH)
  subprojects {
    val module = this
    pluginManager.withPlugin(PUBLISH_PLUGIN) {
      names += module.name
      if (module != bom) {
        bom.pluginManager.withPlugin("java-platform") {
          bom.dependencies.constraints.add("api", bom.dependencies.project(mapOf("path" to module.path)))
        }
      }
    }
  }

  val task =
    tasks.register<CheckPublishedModulesTask>("checkPublishedModules") {
      group = "verification"
      description = "Verifies the docs module tables and the BOM list exactly the published artifacts."
      rootDirectory.set(layout.projectDirectory)
      published.set(provider { names.toSet() })
      constrained.set(
        provider {
          bom.configurations
            .getByName("api")
            .dependencyConstraints
            .map { it.name }
            .toSet()
        },
      )
      tables.from(PUBLISHED_MODULE_TABLES.map { file(it) })
    }
  pluginManager.withPlugin("base") { tasks.named("check") { dependsOn(task) } }
}
