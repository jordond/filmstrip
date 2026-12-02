package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

/**
 * The sentence a closed enum or sealed type carries in its KDoc.
 */
const val CLOSED_SENTENCE: String = "The set is closed, so a `when` over it needs no `else`."

/**
 * The sentence an open sealed type carries in its KDoc.
 */
const val OPEN_SENTENCE: String = "The set is open and grows in minor versions, so a `when` over it needs an `else`."

/**
 * The suffix of the sealed view a dispatched open type declares beside it, as in `VideoCodecArm`.
 */
const val VIEW_SUFFIX: String = "Arm"

internal const val INTERNAL_MARKER = "@InternalFilmstripApi"

private const val OBJC_MARKER = "@HiddenFromObjC"

private val subclassMarker =
  Regex("""@SubclassOptInRequired\(\s*(markerClass\s*=\s*)?InternalFilmstripApi::class\s*\)""")

/**
 * Fails when a public enum, sealed type or labelled set in a module's main sources says the wrong thing about whether
 * it grows, or has the wrong shape for what it says.
 *
 * Every public enum and sealed type outside `@InternalFilmstripApi` carries exactly one of [CLOSED_SENTENCE] and
 * [OPEN_SENTENCE] in its KDoc. A closed set is an enum or a sealed type. An open set is a non-sealed interface marked
 * `@SubclassOptInRequired(InternalFilmstripApi::class)`. When the library switches on it, it also has a sealed view
 * in the same file, named with [VIEW_SUFFIX] and marked `@InternalFilmstripApi`, with no supertype and one marked arm
 * per nested member of the same name. The type declares an abstract `fun arm()` returning the view, and every member
 * overrides it to return its own arm, all marked `@InternalFilmstripApi` and `@HiddenFromObjC`. A `when` that names a
 * member of a viewed type must switch on `.arm()` instead, see [unviewedDispatches]. [viewSources] holds this module's
 * and every library module's main sources, so a backend sees the views core declares. No main source compares a
 * `TrackContent` by equality, see [trackContentEqualities].
 */
@CacheableTask
abstract class OpenClosedTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: ConfigurableFileCollection

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val viewSources: ConfigurableFileCollection

  @get:Input
  abstract val moduleName: Property<String>

  @TaskAction
  fun check() {
    val views =
      viewSources.asFileTree
        .matching { include("**/*Main/**/*.kt") }
        .flatMap { viewsIn(it.readText()) }
        .associate { it.type to it.members }
    val violations =
      sources.asFileTree
        .matching { include("*Main/**/*.kt") }
        .flatMap { file ->
          val source = file.readText()
          (openClosedViolations(source) + trackContentEqualities(source) + unviewedDispatches(source, views))
            .map { "${file.path}:$it" }
        }

    if (violations.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Open or closed sets wrong in ${moduleName.get()} (${violations.size}):")
          violations.forEach { appendLine("  $it") }
        },
      )
    }
  }
}

/**
 * Returns one `line: problem` entry for each public set in [source] whose label or shape is wrong.
 *
 * Lines are 1-based. A type marked `@InternalFilmstripApi`, nested in one that is, or declared inside a function is
 * skipped. A declaration named `Unlisted` fails wherever it is, and so does an extension named `arm`.
 */
fun openClosedViolations(source: String): List<String> {
  val declarations = KotlinOutline.parse(source)
  val code = KotlinOutline.code(source)
  val unlisted = declarations.filter { it.name == "Unlisted" }.map { "${it.line}: Unlisted is not an open set's shape" }
  val extensions =
    Regex("""\b(?:fun|val)\s+(\w+)\.arm\b""").findAll(code).map { match ->
      val type = match.groupValues[1]
      "${lineOf(code, match.range.first)}: $type.arm is an extension, declare an abstract fun arm() in $type"
    }
  return unlisted + extensions +
    declarations.filter { it.isCandidate() }.flatMap { set ->
      val label = set.kdoc?.let(::normalizeKDoc).orEmpty()
      val closed = label.contains(CLOSED_SENTENCE)
      val open = label.contains(OPEN_SENTENCE)
      val where = "${set.line}: ${set.name}"
      when {
        !set.isEnum && !set.isSealed && !closed && !open -> {
          emptyList()
        }
        closed && open -> {
          listOf("$where carries both the open and the closed sentence")
        }
        !closed && !open -> {
          listOf("$where carries neither the open nor the closed sentence")
        }
        closed && !set.isEnum && !set.isSealed -> {
          listOf("$where is labelled closed and is neither an enum nor sealed")
        }
        closed -> {
          emptyList()
        }
        set.isEnum -> {
          listOf("$where is an enum labelled open, make it an interface")
        }
        set.isSealed -> {
          listOf("$where is labelled open and sealed, make it a non-sealed interface")
        }
        !set.isInterface -> {
          listOf("$where is labelled open and is not an interface")
        }
        set.annotations.none { subclassMarker.containsMatchIn(it) } -> {
          listOf("$where is labelled open without @SubclassOptInRequired(InternalFilmstripApi::class)")
        }
        else -> {
          viewViolations(set, declarations, code)
        }
      }
    }
}

private fun viewViolations(
  set: KotlinDeclaration,
  declarations: List<KotlinDeclaration>,
  code: String,
): List<String> {
  val viewName = set.name + VIEW_SUFFIX
  val lines = code.lines()
  val view = declarations.firstOrNull { it.parent === set.parent && it.name == viewName }
  if (view == null) {
    val declaresArm = armFunctions(lines, set, declarations).any { !it.isOverride }
    if (!declaresArm) return emptyList()
    return listOf("${set.line}: ${set.name} declares arm() but $viewName is not in its file")
  }
  val where = "${view.line}: $viewName"
  val members = declarations.filter { it.parent === set && set.name in it.supertypes }
  val arms = declarations.filter { it.parent === view }
  return buildList {
    if (!view.isSealed || !view.isInterface) add("$where is not a sealed interface")
    if (!view.annotatedInternal) add("$where is not marked $INTERNAL_MARKER")
    if (view.supertypes.isNotEmpty()) add("$where has a supertype, which leaks it into a consumer's inferred types")
    val declared = armFunctions(lines, set, declarations).firstOrNull { !it.isOverride }
    if (declared == null || !declared.isAbstract || declared.returns != viewName) {
      add("${set.line}: ${set.name} declares no abstract fun arm(): $viewName")
    }
    declared?.let { addAll(markerViolations(it, "${set.name}.arm")) }
    members.forEach { member ->
      val at = "${member.line}: ${set.name}.${member.name}"
      if (viewName in member.supertypes) add("$at implements $viewName, override arm() instead")
      val override = armFunctions(lines, member, declarations).firstOrNull { it.isOverride }
      if (override == null) {
        add("$at does not override arm()")
      } else {
        addAll(markerViolations(override, "${set.name}.${member.name}.arm"))
        val body = member.body?.let { lines.subList(it.first - 1, it.last).joinToString("\n") }.orEmpty()
        if (!Regex("""\b$viewName\.${member.name}\b""").containsMatchIn(body)) {
          add("$at does not return $viewName.${member.name} from arm()")
        }
      }
      if (arms.none { it.name == member.name }) add("$at has no arm in $viewName")
    }
    arms.forEach { arm ->
      val at = "${arm.line}: $viewName.${arm.name}"
      if (!arm.annotatedInternal) add("$at is not marked $INTERNAL_MARKER")
      if (members.none { it.name == arm.name }) add("$at has no member in ${set.name}")
    }
  }
}

private class ArmFunction(
  val line: Int,
  val annotations: String,
  val isOverride: Boolean,
  val isAbstract: Boolean,
  val returns: String?,
)

/**
 * The `fun arm()` declarations in [owner]'s own body, leaving out the bodies of the types nested in it.
 */
private fun armFunctions(
  lines: List<String>,
  owner: KotlinDeclaration,
  declarations: List<KotlinDeclaration>,
): List<ArmFunction> {
  val body = owner.body ?: return emptyList()
  val nested = declarations.filter { it.parent === owner }.map { it.line..(it.body?.last ?: it.line) }
  val signature = Regex("""\b(override\s+)?fun\s+arm\(\)\s*(?::\s*(\w+))?\s*(=|\{)?""")
  return body.filter { row -> nested.none { row in it } }.mapNotNull { row ->
    val line = lines[row - 1]
    val match = signature.find(line) ?: return@mapNotNull null
    val above = (row - 2 downTo 0).map { lines[it].trim() }.takeWhile { it.startsWith("@") }
    ArmFunction(
      line = row,
      annotations = (above + line.substring(0, match.range.first)).joinToString(" "),
      isOverride = match.groups[1] != null,
      isAbstract = match.groups[3] == null,
      returns = match.groups[2]?.value,
    )
  }
}

private fun markerViolations(
  function: ArmFunction,
  name: String,
): List<String> =
  listOf(INTERNAL_MARKER, OBJC_MARKER)
    .filter { it !in function.annotations }
    .map { "${function.line}: $name() is not marked $it" }

private fun lineOf(
  code: String,
  offset: Int,
): Int = code.substring(0, offset).count { it == '\n' } + 1

/**
 * Returns one `line: problem` entry for each place [source] compares a `TrackContent` member with `==` or `!=`.
 *
 * Comments and strings are skipped. A track's streams are read through `carriesAudio` and `carriesVideo`, which match
 * every member, so a comparison here is a read a new kind would slip past.
 */
fun trackContentEqualities(source: String): List<String> {
  val comparison = Regex("""(==|!=)\s*TrackContent\.\w+|TrackContent\.\w+\s*(==|!=)""")
  return KotlinOutline.code(source).lines().mapIndexedNotNull { index, line ->
    if (comparison.containsMatchIn(line)) {
      "${index + 1}: compares a TrackContent by equality, read carriesAudio or carriesVideo"
    } else {
      null
    }
  }
}

private fun KotlinDeclaration.isCandidate(): Boolean =
  !isLocal &&
    !isActual &&
    generateSequence(this) { it.parent }.all { it.isPublic && !it.annotatedInternal }

private fun normalizeKDoc(kdoc: String): String =
  kdoc
    .removePrefix("/**")
    .removeSuffix("*/")
    .lines()
    .joinToString(" ") { it.trim().removePrefix("*").trim() }
    .replace(Regex("\\s+"), " ")

/**
 * Registers `checkOpenClosed` over the main source sets of this project.
 */
fun Project.configureOpenClosedCheck() {
  tasks.register<OpenClosedTask>("checkOpenClosed") {
    group = "verification"
    description = "Verifies every public set in $path says whether it grows, in the shape it has."
    moduleName.set(path)
    sources.from(layout.projectDirectory.dir("src"))
    viewSources.from(layout.projectDirectory.dir("src"))
    viewSources.from(
      rootProject.layout.projectDirectory.asFileTree.matching {
        include("filmstrip*/src/*Main/**/*.kt")
      },
    )
  }
}
