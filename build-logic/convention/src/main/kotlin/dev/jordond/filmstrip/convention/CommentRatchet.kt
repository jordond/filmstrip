package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import org.gradle.work.DisableCachingByDefault
import java.io.File

const val COMMENT_BASELINE_PATH: String = "gradle/comment-baseline.txt"

private val REGION_MARKER = Regex("""^//\s*(region|endregion)\b""")

private val DECLARATION =
  Regex(
    """^\s*(?:@[\w.:]+(?:\([^)]*\))?\s+)*((?:[a-z]+\s+)*?)""" +
      """(class|interface|object|fun|val|var|constructor|init|typealias)\b(\s+interface\b)?""",
  )

private val VISIBILITY_HIDDEN = Regex("""\b(private|internal)\b""")

private val LOCAL_BODY = setOf("fun", "val", "var", "constructor", "init")

fun bannedComments(
  path: String,
  text: String,
  published: Boolean,
): List<SourceComment> {
  val language = languageOf(path) ?: return emptyList()
  val scanned = scanSource(text, language)
  val docsAllowed = published && path.endsWith(".kt") && !isTestSourceSet(path)
  val scopes = if (docsAllowed) declarationScopes(scanned.code) else null
  return scanned.comments.filter { comment ->
    when (comment.kind) {
      SourceComment.Kind.Line -> !REGION_MARKER.containsMatchIn(comment.text)
      SourceComment.Kind.Block -> true
      SourceComment.Kind.Doc -> scopes == null || !scopes.documentsPublicDeclaration(comment.lastLine)
    }
  }
}

fun isTestSourceSet(path: String): Boolean {
  val segments = path.split('/')
  return segments.indices.any { i ->
    segments[i] == "src" && segments.getOrNull(i + 1)?.let { it == "test" || it.endsWith("Test") } == true
  }
}

private class DeclarationScopes(
  private val lines: List<String>,
  private val hidden: BooleanArray,
) {
  fun documentsPublicDeclaration(docLastLine: Int): Boolean {
    var index = docLastLine - 1
    if (lines.getOrNull(index)?.isBlank() != false) index++
    while (index < lines.size) {
      val line = lines[index].trim()
      val annotationOnly = line.startsWith("@") && DECLARATION.find(line) == null
      if (line.isNotEmpty() && !annotationOnly) break
      index++
    }
    val line = lines.getOrNull(index)?.trim() ?: return false
    if (line.startsWith("package ") || line.startsWith("import ")) return false
    if (hidden[index]) return false
    val modifiers = DECLARATION.find(line)?.groupValues?.get(1) ?: return true
    return !VISIBILITY_HIDDEN.containsMatchIn(modifiers)
  }
}

private fun declarationScopes(code: String): DeclarationScopes {
  val lines = code.split('\n')
  val hidden = BooleanArray(lines.size)
  val stack = ArrayDeque(listOf(false))
  var parens = 0
  var pending: Boolean? = null
  lines.forEachIndexed { index, line ->
    val enclosing = stack.last()
    hidden[index] = if (parens > 0) pending ?: enclosing else enclosing
    if (parens == 0) {
      DECLARATION.find(line)?.let { match ->
        val (modifiers, keyword, funInterface) = match.destructured
        val local = keyword in LOCAL_BODY && funInterface.isEmpty()
        pending = enclosing || local || VISIBILITY_HIDDEN.containsMatchIn(modifiers)
      }
    }
    for (c in line) {
      when (c) {
        '(', '[' -> {
          parens++
        }
        ')', ']' -> {
          parens = (parens - 1).coerceAtLeast(0)
        }
        '{' -> {
          stack.addLast(pending ?: stack.last())
          pending = null
        }
        '}' -> {
          if (stack.size > 1) stack.removeLast()
          pending = null
        }
      }
    }
  }
  return DeclarationScopes(lines, hidden)
}

fun parseCommentBaseline(text: String): Map<String, Int> =
  text
    .lineSequence()
    .filter { it.isNotBlank() }
    .associate { line ->
      val count = line.substringAfterLast(' ')
      line.substringBeforeLast(' ') to count.toInt()
    }

fun formatCommentBaseline(counts: Map<String, Int>): String =
  counts
    .filterValues { it > 0 }
    .toSortedMap()
    .entries
    .joinToString("") { (path, count) -> "$path $count\n" }

data class CommentDrift(
  val grown: Map<String, Pair<Int, Int>>,
  val shrunk: Map<String, Pair<Int, Int>>,
)

fun commentDrift(
  baseline: Map<String, Int>,
  current: Map<String, Int>,
): CommentDrift {
  val paths = (baseline.keys + current.keys).toSortedSet()
  val pairs = paths.associateWith { (baseline[it] ?: 0) to (current[it] ?: 0) }
  return CommentDrift(
    grown = pairs.filterValues { (allowed, now) -> now > allowed },
    shrunk = pairs.filterValues { (allowed, now) -> now < allowed },
  )
}

@DisableCachingByDefault(because = "Reads the whole source tree and is cheap to rerun")
abstract class CommentScanTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: ConfigurableFileCollection

  @get:Input
  abstract val publishedDirs: SetProperty<String>

  @get:Internal
  abstract val rootDirectory: DirectoryProperty

  @get:Internal
  abstract val baseline: RegularFileProperty

  @get:OutputFile
  abstract val report: RegularFileProperty

  protected fun scan(): Map<String, Int> {
    val root = rootDirectory.get().asFile
    val published = publishedDirs.get()
    val counts = sortedMapOf<String, Int>()
    val lines = mutableListOf<String>()
    sources.asFileTree.files.sorted().forEach { file ->
      val path = file.relativeTo(root).invariantSeparatorsPath
      val isPublished = published.any { path.startsWith("$it/") }
      val banned = bannedComments(path, file.readText(), isPublished)
      if (banned.isNotEmpty()) {
        counts[path] = banned.sumOf { it.lineCount }
        banned.forEach { lines += "$path:${it.firstLine}-${it.lastLine} ${it.kind.name.lowercase()}" }
      }
    }
    report.get().asFile.apply {
      parentFile.mkdirs()
      writeText(lines.joinToString("\n", postfix = "\n"))
    }
    return counts
  }

  protected fun readBaseline(): Map<String, Int>? =
    baseline
      .get()
      .asFile
      .takeIf(File::exists)
      ?.let { parseCommentBaseline(it.readText()) }
}

@DisableCachingByDefault(because = "Reads the whole source tree and is cheap to rerun")
abstract class CheckCommentsTask : CommentScanTask() {
  @TaskAction
  fun check() {
    val drift = commentDrift(readBaseline() ?: emptyMap(), scan())
    if (drift.grown.isEmpty() && drift.shrunk.isEmpty()) return
    val reportPath = report.get().asFile.path
    throw GradleException(
      buildString {
        if (drift.grown.isNotEmpty()) {
          appendLine("Comments are banned. These files gained banned comment lines, listed in $reportPath:")
          drift.grown.forEach { (path, counts) -> appendLine("  $path: ${counts.second}, baseline ${counts.first}") }
        }
        if (drift.shrunk.isNotEmpty()) {
          appendLine("These files dropped banned comment lines. Run updateCommentBaseline to lock the drop in:")
          drift.shrunk.forEach { (path, counts) -> appendLine("  $path: ${counts.second}, baseline ${counts.first}") }
        }
      },
    )
  }
}

@DisableCachingByDefault(because = "Writes a checked-in file")
abstract class UpdateCommentBaselineTask : CommentScanTask() {
  @TaskAction
  fun update() {
    val current = scan()
    val existing = readBaseline()
    if (existing != null) {
      val grown = commentDrift(existing, current).grown
      if (grown.isNotEmpty()) {
        throw GradleException(
          buildString {
            appendLine("The comment baseline only shrinks. Delete the new comments in:")
            grown.forEach { (path, counts) -> appendLine("  $path: ${counts.second}, baseline ${counts.first}") }
          },
        )
      }
    }
    baseline.get().asFile.writeText(formatCommentBaseline(current))
  }
}

@DisableCachingByDefault(because = "Rewrites source files in place")
abstract class DeleteCommentsTask : CommentScanTask() {
  @get:Input
  abstract val scopes: ListProperty<String>

  @TaskAction
  fun delete() {
    val root = rootDirectory.get().asFile
    val published = publishedDirs.get()
    val prefixes = scopes.get()
    if (prefixes.isEmpty()) throw GradleException("Pass -PcommentScope=<path>[,<path>] to say which files to clean.")
    var lines = 0
    sources.asFileTree.files.sorted().forEach { file ->
      val path = file.relativeTo(root).invariantSeparatorsPath
      if (prefixes.none { path == it || path.startsWith(it.trimEnd('/') + "/") }) return@forEach
      val text = file.readText()
      val banned = bannedComments(path, text, published.any { path.startsWith("$it/") })
      if (banned.isNotEmpty()) {
        file.writeText(withoutComments(text, banned))
        lines += banned.sumOf { it.lineCount }
      }
    }
    logger.lifecycle("Deleted $lines banned comment lines under ${prefixes.joinToString()}")
    scan()
  }
}

private val COMMENT_SCAN_EXCLUDES =
  listOf(
    "**/build/**",
    "**/.gradle/**",
    "**/.kotlin/**",
    "**/node_modules/**",
    "**/.wrangler/**",
    "**/.astro/**",
    "**/Pods/**",
    "**/xcuserdata/**",
    ".claude/**",
    ".idea/**",
    "docs/**",
    "dokka/**",
    "scratchpad/**",
    "website/dist/**",
  )

fun Project.configureCommentRatchet() {
  val published = sortedSetOf<String>()
  subprojects {
    val module = this
    pluginManager.withPlugin("com.vanniktech.maven.publish") {
      published += module.projectDir.relativeTo(rootDir).invariantSeparatorsPath
    }
  }

  fun CommentScanTask.configure(reportName: String) {
    group = "verification"
    rootDirectory.set(layout.projectDirectory)
    baseline.set(layout.projectDirectory.file(COMMENT_BASELINE_PATH))
    publishedDirs.set(provider { published.toSet() })
    report.set(layout.buildDirectory.file("reports/comments/$reportName.txt"))
    sources.from(
      fileTree(layout.projectDirectory) {
        include("**/*.kt", "**/*.kts", "**/*.swift", "**/*.ts")
        exclude(COMMENT_SCAN_EXCLUDES)
      },
    )
  }

  val check =
    tasks.register<CheckCommentsTask>("checkComments") {
      description = "Verifies no source file holds more banned comment lines than $COMMENT_BASELINE_PATH allows."
      configure("banned")
      inputs.file(baseline).optional()
    }
  tasks.register<DeleteCommentsTask>("deleteComments") {
    description = "Deletes the banned comments in the files under -PcommentScope, a comma separated list of paths."
    configure("deleted")
    scopes.set(
      providers
        .gradleProperty("commentScope")
        .map { scope ->
          scope.split(',').map(String::trim).filter(String::isNotEmpty)
        }.orElse(emptyList()),
    )
    outputs.upToDateWhen { false }
  }
  tasks.register<UpdateCommentBaselineTask>("updateCommentBaseline") {
    description = "Lowers $COMMENT_BASELINE_PATH to the banned comment lines left in the tree."
    configure("baseline-update")
  }
  pluginManager.withPlugin("base") { tasks.named("check") { dependsOn(check) } }
}
