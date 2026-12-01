package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

/**
 * Properties a type computes from its other fields, so they have a getter and no `with…` copy. Keyed by the class's
 * JVM binary name.
 */
val ABI_COMPUTED_PROPERTIES: Map<String, Set<String>> =
  mapOf(
    "dev/jordond/filmstrip/edit/Composition" to setOf("clips", "duration"),
    "dev/jordond/filmstrip/edit/Track" to setOf("duration"),
    "dev/jordond/filmstrip/edit/Clip" to setOf("duration"),
    "dev/jordond/filmstrip/compose/ui/geometry/StripGrid" to setOf("count", "positions"),
    "dev/jordond/filmstrip/compose/ui/geometry/TimelineScale" to setOf("contentWidthPx"),
  )

/**
 * JVM classes whose only constructor line reads like a default stub and is not one, with the reason.
 *
 * The dump writes a public constructor that takes a value class as one synthetic line. When its last parameter is an
 * `Int` that line ends the way a default stub's mask does, and the text alone cannot tell them apart.
 */
val ABI_STUB_LOOKALIKES: Map<String, String> = emptyMap()

/**
 * Fails when a dump shows a public class shape the constructor rules forbid.
 *
 * Three rules, each read off the dumps alone. A class with `component1` and `copy` is a public `data class`. A JVM
 * default stub with no other constructor beside it belongs to a gated constructor that kept a default. A class with
 * any `with…` copy needs one for every getter, minus the computed properties named in [computedProperties].
 */
abstract class AbiShapeTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val dumps: ConfigurableFileCollection

  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  @get:Input
  abstract val computedProperties: MapProperty<String, Set<String>>

  @get:Input
  abstract val stubLookalikes: MapProperty<String, String>

  @TaskAction
  fun check() {
    val computed = computedProperties.get()
    val lookalikes = stubLookalikes.get().keys
    val violations =
      dumps.files.sortedBy { it.path }.flatMap { file ->
        val dump = file.readText()
        val path = file.relativeTo(rootDirectory.get().asFile).path
        abiShapeViolations(dump, computed, lookalikes).map { "$path: $it" }
      }

    if (violations.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("ABI shape violations (${violations.size}):")
          violations.forEach { appendLine("  - $it") }
        },
      )
    }
  }
}

/**
 * Every shape rule [dump] breaks, one line each.
 */
internal fun abiShapeViolations(
  dump: String,
  computed: Map<String, Set<String>>,
  lookalikes: Set<String>,
): List<String> {
  val dataClasses = dataClasses(dump).map { "$it is a public data class" }
  if (isKlibDump(dump)) return dataClasses
  val stubs =
    defaultStubsWithoutSibling(dump)
      .filterNot { it in lookalikes }
      .map { "$it has a default on a constructor the dump does not show" }
  val copies =
    missingCopies(dump, computed).map { (owner, properties) ->
      "$owner has with… copies but none for ${properties.joinToString()}"
    }
  return dataClasses + stubs + copies
}

/**
 * Classes in [dump] that declare both `component1` and `copy`, the members a `data class` generates.
 *
 * Reads either dump format.
 */
internal fun dataClasses(dump: String): List<String> {
  if (isKlibDump(dump)) {
    val members =
      klibDeclarations(dump).groupBy(::klibOwner) { line ->
        line.substringAfter(" // ").substringBefore('|').substringAfterLast('.')
      }
    return members.filterValues { "component1" in it && "copy" in it }.keys.sorted()
  }
  return jvmClasses(dump)
    .filterValues { members ->
      members.any { DATA_MEMBER.find(it)?.groupValues?.get(1) == "component1" } &&
        members.any { DATA_MEMBER.find(it)?.groupValues?.get(1) == "copy" }
    }.keys
    .sorted()
}

private val DATA_MEMBER = Regex("""^public (?:final |open )*fun (component1|copy)(?:-[\w]+)? \(""")

private val DEFAULT_STUB = Regex("""<init> \(.*ILkotlin/jvm/internal/DefaultConstructorMarker;\)V$""")

/**
 * JVM classes whose only constructor line is a default stub.
 *
 * The dump filter drops a gated constructor but not the synthetic stub its defaults generate, so a stub with no
 * sibling is a default the dump cannot see.
 */
internal fun defaultStubsWithoutSibling(jvmDump: String): List<String> =
  jvmClasses(jvmDump)
    .filterValues { members ->
      val constructors = members.filter { " <init> (" in it }
      constructors.size == 1 && DEFAULT_STUB.containsMatchIn(constructors.single())
    }.keys
    .sorted()

private val GETTER = Regex("""^public (?:final |abstract |open )*fun get([A-Z]\w*)(?:-[\w]+)? \(\)""")
private val COPY = Regex("""^public (?:final |open )*fun with([A-Z]\w*)(?:-[\w]+)? \(""")

/**
 * Per class in a JVM [jvmDump] that has at least one `with…` copy, the properties that have a getter and no copy.
 *
 * A property listed for its class in [computed] needs no copy.
 */
internal fun missingCopies(
  jvmDump: String,
  computed: Map<String, Set<String>>,
): Map<String, List<String>> =
  jvmClasses(jvmDump)
    .mapValues { (owner, members) ->
      val copies = members.mapNotNull { COPY.find(it)?.groupValues?.get(1) }.toSet()
      if (copies.isEmpty()) return@mapValues emptyList()
      members
        .mapNotNull { GETTER.find(it)?.groupValues?.get(1) }
        .filter { it !in copies }
        .map { it.replaceFirstChar(Char::lowercaseChar) }
        .filter { it !in computed[owner].orEmpty() }
        .distinct()
        .sorted()
    }.filterValues { it.isNotEmpty() }

/**
 * Registers `checkAbiShape` on the root project, over every module's dumps.
 */
fun Project.configureAbiShapeCheck() {
  tasks.register<AbiShapeTask>("checkAbiShape") {
    group = "verification"
    description = "Verifies the ABI dumps show no public data class, hidden default or missing with… copy."
    rootDirectory.set(layout.projectDirectory)
    dumps.from(provider { abiDumps(rootDir) })
    computedProperties.set(ABI_COMPUTED_PROPERTIES)
    stubLookalikes.set(ABI_STUB_LOOKALIKES)
  }
}
