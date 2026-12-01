package dev.jordond.filmstrip.convention

/**
 * A class-like declaration [KotlinOutline] found, with what the open and closed check reads off it.
 */
internal class KotlinDeclaration(
  val name: String,
  val line: Int,
  val kind: String,
  val modifiers: Set<String>,
  val annotations: List<String>,
  val supertypes: List<String>,
  val kdoc: String?,
  val parent: KotlinDeclaration?,
  val isLocal: Boolean,
) {
  /**
   * The lines from this declaration's opening brace to its closing one, or null when it has no body.
   */
  var body: IntRange? = null
    internal set

  val annotatedInternal: Boolean get() = annotations.any { INTERNAL_MARKER in it }
  val isInterface: Boolean get() = kind == "interface"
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
    val opened = mutableMapOf<KotlinDeclaration, Int>()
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
          val sameLine =
            match.groupValues[1]
              .split(Regex("\\s+(?=@)"))
              .map { it.trim() }
              .filter { it.isNotEmpty() }
          val enclosing = scopes.lastOrNull()
          val local = scopes.isNotEmpty() && enclosing == null
          val declaration =
            KotlinDeclaration(
              name = match.groupValues[4].ifEmpty { "Companion" },
              line = index + 1,
              kind = match.groupValues[3],
              modifiers = words.toSet(),
              annotations = annotationsAbove(codeLines, index) + sameLine,
              supertypes = supertypes(head(codeLines, index, match.range.last + 1)),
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
              pending?.let { opened[it] = index + 1 }
              scopes.addLast(pending)
              pending = null
            }
          }
          '}' -> {
            if (parens == 0) {
              scopes.removeLastOrNull()?.let { closed -> closed.body = opened.getValue(closed)..index + 1 }
            }
          }
        }
      }
      val continues = code.trimEnd().let { it.endsWith(",") || it.endsWith(":") }
      if (parens == 0 && pending != null && !continues && endsDeclaration(codeLines, index)) pending = null
    }
    return declarations
  }

  /**
   * The text of a declaration after its name, up to its body or its end, joined over the lines it spans.
   */
  private fun head(
    lines: List<String>,
    index: Int,
    start: Int,
  ): String {
    val out = StringBuilder()
    var parens = 0
    var row = index
    var column = start
    while (row < lines.size) {
      val line = lines[row]
      while (column < line.length) {
        val char = line[column++]
        when (char) {
          '(' -> parens++
          ')' -> parens--
          '{' -> if (parens == 0) return out.toString()
        }
        out.append(char)
      }
      val continues = line.trimEnd().let { it.endsWith(",") || it.endsWith(":") }
      val blankNext = lines.getOrNull(row + 1)?.isBlank() != false
      if (parens == 0 && (blankNext || (!continues && endsDeclaration(lines, row)))) return out.toString()
      out.append(' ')
      row++
      column = 0
    }
    return out.toString()
  }

  /**
   * The simple names after the top-level `:` of a declaration head, so `Codec.H264` reads `H264` and `Shape()` reads
   * `Shape`.
   */
  private fun supertypes(head: String): List<String> {
    var parens = 0
    var angles = 0
    var colon = -1
    for ((i, char) in head.withIndex()) {
      when (char) {
        '(' -> parens++
        ')' -> parens--
        '<' -> angles++
        '>' -> angles--
        ':' -> if (parens == 0 && angles == 0) colon = i
      }
      if (colon >= 0) break
    }
    if (colon < 0) return emptyList()
    val names = mutableListOf<String>()
    val current = StringBuilder()
    parens = 0
    angles = 0
    for (char in head.substring(colon + 1)) {
      when {
        char == '(' -> {
          parens++
        }
        char == ')' -> {
          parens--
        }
        char == '<' -> {
          angles++
        }
        char == '>' -> {
          angles--
        }
        char == ',' && parens == 0 && angles == 0 -> {
          names += current.toString()
          current.clear()
        }
        parens == 0 && angles == 0 -> {
          current.append(char)
        }
      }
    }
    names += current.toString()
    return names
      .mapNotNull {
        Regex("""^\s*([\w.]+)""")
          .find(it)
          ?.groupValues
          ?.get(1)
          ?.substringAfterLast('.')
      }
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
