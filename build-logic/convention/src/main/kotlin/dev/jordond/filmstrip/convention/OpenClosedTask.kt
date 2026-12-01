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
 * The name of the hidden arm an open sealed type declares.
 */
const val UNLISTED_ARM: String = "Unlisted"

private const val INTERNAL_MARKER = "@InternalFilmstripApi"

/**
 * Fails when a public enum or sealed type in a module's main sources says the wrong thing about whether it grows.
 *
 * Every public enum and sealed type outside `@InternalFilmstripApi` carries exactly one of [CLOSED_SENTENCE] and
 * [OPEN_SENTENCE] in its KDoc. An enum is always closed. An open sealed type declares a nested [UNLISTED_ARM] marked
 * `@InternalFilmstripApi`, and a closed one declares none. No main source compares a `TrackContent` by equality, see
 * [trackContentEqualities].
 */
@CacheableTask
abstract class OpenClosedTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: ConfigurableFileCollection

  @get:Input
  abstract val moduleName: Property<String>

  @TaskAction
  fun check() {
    val violations =
      sources.asFileTree
        .matching { include("*Main/**/*.kt") }
        .flatMap { file ->
          val source = file.readText()
          (openClosedViolations(source) + trackContentEqualities(source)).map { "${file.path}:$it" }
        }

    if (violations.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Open or closed labels wrong in ${moduleName.get()} (${violations.size}):")
          violations.forEach { appendLine("  $it") }
        },
      )
    }
  }
}

/**
 * Returns one `line: problem` entry for each public enum or sealed type in [source] whose label or shape is wrong.
 *
 * Lines are 1-based. A type marked `@InternalFilmstripApi`, nested in one that is, or declared inside a function is
 * skipped.
 */
fun openClosedViolations(source: String): List<String> {
  val declarations = KotlinOutline.parse(source)
  return declarations.filter { it.isCheckedSet() }.flatMap { set ->
    val label = set.kdoc?.let(::normalizeKDoc).orEmpty()
    val closed = label.contains(CLOSED_SENTENCE)
    val open = label.contains(OPEN_SENTENCE)
    val arm = declarations.firstOrNull { it.parent === set && it.name == UNLISTED_ARM }
    val where = "${set.line}: ${set.name}"
    when {
      closed && open -> listOf("$where carries both the open and the closed sentence")
      !closed && !open -> listOf("$where carries neither the open nor the closed sentence")
      set.isEnum && open -> listOf("$where is an enum labelled open, make it a sealed interface with $UNLISTED_ARM")
      open && arm == null -> listOf("$where is labelled open and declares no $UNLISTED_ARM")
      open && arm != null && !arm.annotatedInternal -> listOf("$where declares $UNLISTED_ARM without $INTERNAL_MARKER")
      closed && arm != null -> listOf("$where is labelled closed and declares $UNLISTED_ARM")
      else -> emptyList()
    }
  }
}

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

private fun KotlinDeclaration.isCheckedSet(): Boolean =
  (isEnum || isSealed) &&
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
 * A class-like declaration [KotlinOutline] found, with what the open and closed check reads off it.
 */
internal class KotlinDeclaration(
  val name: String,
  val line: Int,
  val modifiers: Set<String>,
  val annotatedInternal: Boolean,
  val kdoc: String?,
  val parent: KotlinDeclaration?,
  val isLocal: Boolean,
) {
  val isEnum: Boolean get() = "enum" in modifiers
  val isSealed: Boolean get() = "sealed" in modifiers
  val isActual: Boolean get() = "actual" in modifiers
  val isPublic: Boolean get() = "public" in modifiers
}

/**
 * Reads the class, interface and object declarations of a Kotlin file without a compiler.
 *
 * Comments and string contents are blanked first, so braces and keywords inside them count for nothing. A declaration's
 * parent is the declaration whose body it sits in, and one inside a function body is local.
 */
internal object KotlinOutline {
  private val modifierWords =
    setOf(
      "public",
      "private",
      "internal",
      "protected",
      "sealed",
      "enum",
      "data",
      "value",
      "abstract",
      "open",
      "inner",
      "annotation",
      "fun",
      "expect",
      "actual",
      "companion",
      "final",
    )

  private val header =
    Regex("""^\s*((?:@[\w.:]+(?:\([^)]*\))?\s+)*)((?:\w+\s+)*?)(class|interface|object)\b\s*(\w+)?""")

  /**
   * The source with comments and string contents blanked, line breaks kept.
   */
  fun code(source: String): String = blank(source).code

  fun parse(source: String): List<KotlinDeclaration> {
    val blanked = blank(source)
    val codeLines = blanked.code.lines()
    val declarations = mutableListOf<KotlinDeclaration>()
    val scopes = ArrayDeque<KotlinDeclaration?>()
    var pending: KotlinDeclaration? = null
    var parens = 0

    codeLines.forEachIndexed { index, code ->
      header.find(code)?.let { match ->
        val words =
          match.groupValues[2]
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (words.all { it in modifierWords }) {
          val sameLine = match.groupValues[1]
          val enclosing = scopes.lastOrNull()
          val local = scopes.isNotEmpty() && enclosing == null
          val declaration =
            KotlinDeclaration(
              name = match.groupValues[4].ifEmpty { "Companion" },
              line = index + 1,
              modifiers = words.toSet(),
              annotatedInternal =
                INTERNAL_MARKER in sameLine || annotationsAbove(codeLines, index).any { INTERNAL_MARKER in it },
              kdoc = kdocAbove(codeLines, blanked.kdocs, index),
              parent = if (local) null else enclosing,
              isLocal = local || generateSequence(enclosing) { it.parent }.any { it.isLocal },
            )
          declarations += declaration
          pending = declaration
        }
      }
      for (char in code) {
        when (char) {
          '(' -> {
            parens++
          }
          ')' -> {
            parens--
          }
          '{' -> {
            if (parens == 0) {
              scopes.addLast(pending)
              pending = null
            }
          }
          '}' -> {
            if (parens == 0) scopes.removeLastOrNull()
          }
        }
      }
      val continues = code.trimEnd().let { it.endsWith(",") || it.endsWith(":") }
      if (parens == 0 && pending != null && !continues && endsDeclaration(codeLines, index)) pending = null
    }
    return declarations
  }

  private fun endsDeclaration(
    lines: List<String>,
    index: Int,
  ): Boolean {
    val next = lines.drop(index + 1).firstOrNull { it.isNotBlank() }?.trim() ?: return true
    return !(
      next.startsWith("{") || next.startsWith(":") || next.startsWith(")") || next.startsWith("constructor") ||
        next.startsWith("@") || next.startsWith("where") || next.startsWith(",") || next.startsWith("by ")
    )
  }

  private fun annotationsAbove(
    lines: List<String>,
    index: Int,
  ): List<String> = (index - 1 downTo 0).map { lines[it].trim() }.takeWhile { it.startsWith("@") }

  private fun kdocAbove(
    lines: List<String>,
    kdocs: Map<Int, String>,
    index: Int,
  ): String? {
    val above = index - 1 - annotationsAbove(lines, index).size
    return kdocs[above]
  }

  private class Blanked(
    val code: String,
    val kdocs: Map<Int, String>,
  )

  /**
   * Replaces comments and string contents with spaces, keeping line breaks, and collects each KDoc by its last line.
   */
  private fun blank(source: String): Blanked {
    val out = StringBuilder(source.length)
    val kdocs = mutableMapOf<Int, String>()
    var line = 0
    var i = 0

    fun keep(char: Char) {
      out.append(if (char == '\n') '\n' else ' ')
      if (char == '\n') line++
    }
    while (i < source.length) {
      val blockComment = source.startsWith("/*", i)
      when {
        source.startsWith("//", i) -> {
          while (i < source.length && source[i] != '\n') keep(source[i++])
        }
        blockComment -> {
          val start = i
          var depth = 0
          do {
            when {
              source.startsWith("/*", i) -> {
                depth++
                keep(source[i++])
                keep(source[i++])
              }
              source.startsWith("*/", i) -> {
                depth--
                keep(source[i++])
                keep(source[i++])
              }
              else -> {
                keep(source[i++])
              }
            }
          } while (depth > 0 && i < source.length)
          if (source.startsWith("/**", start)) kdocs[line] = source.substring(start, i)
        }
        source.startsWith("\"\"\"", i) -> {
          out.append("\"\"\"")
          i += 3
          while (i < source.length && !source.startsWith("\"\"\"", i)) keep(source[i++])
          out.append("\"\"\"")
          i += 3
        }
        source[i] == '"' || source[i] == '\'' -> {
          val quote = source[i]
          out.append(source[i++])
          while (i < source.length && source[i] != quote && source[i] != '\n') {
            if (source[i] == '\\') keep(source[i++])
            if (i < source.length) keep(source[i++])
          }
          if (i < source.length && source[i] == quote) out.append(source[i++])
        }
        else -> {
          if (source[i] == '\n') line++
          out.append(source[i++])
        }
      }
    }
    return Blanked(out.toString(), kdocs)
  }
}

/**
 * Registers `checkOpenClosed` over the main source sets of this project.
 */
fun Project.configureOpenClosedCheck() {
  tasks.register<OpenClosedTask>("checkOpenClosed") {
    group = "verification"
    description = "Verifies every public enum and sealed type in $path says whether it grows, in the shape it has."
    moduleName.set(path)
    sources.from(layout.projectDirectory.dir("src"))
  }
}
