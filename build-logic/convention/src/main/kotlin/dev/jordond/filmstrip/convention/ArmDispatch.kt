package dev.jordond.filmstrip.convention

/**
 * An open type the library switches on, with the simple names of the members its view lists.
 */
data class OpenView(
  val type: String,
  val members: Set<String>,
)

/**
 * Returns every open type in [source] that has a sealed view beside it, with the nested members implementing the type.
 */
fun viewsIn(source: String): List<OpenView> {
  val declarations = KotlinOutline.parse(source)
  return declarations.mapNotNull { view ->
    val type = view.name.removeSuffix(VIEW_SUFFIX)
    if (type == view.name || !view.isSealed || !view.annotatedInternal) return@mapNotNull null
    val set = declarations.firstOrNull { it.name == type && it.parent === view.parent } ?: return@mapNotNull null
    val members = declarations.filter { it.parent === set && type in it.supertypes }.map { it.name }
    OpenView(type, members.toSet())
  }
}

/**
 * Returns one `line: problem` entry for each `when` in [source] whose branch names a member of a type in [views]. The
 * library switches on `.arm()` and names the arm instead, so a new member does not build until each `when` handles it.
 *
 * This reads text, not types. A branch names a member as `Type.Member`, qualified or not, or by the short name an
 * import of `…Type.Member` brings in. Only a `when` with a subject is read, and only its own branch conditions, so a
 * `when` nested in a branch body is read on its own.
 */
fun unviewedDispatches(
  source: String,
  views: Map<String, Set<String>>,
): List<String> {
  if (views.isEmpty()) return emptyList()
  val code = KotlinOutline.code(source)
  val imported =
    Regex("""^\s*import\s+[\w.]*?\b(\w+)\.(\w+)\s*$""", RegexOption.MULTILINE)
      .findAll(code)
      .filter { views[it.groupValues[1]]?.contains(it.groupValues[2]) == true }
      .associate { it.groupValues[2] to it.groupValues[1] }
  val qualified = Regex("""\b([A-Z]\w*)\.([A-Z]\w*)\b""")
  val short = Regex("""(?<![.\w])([A-Z]\w*)\b""")

  return Regex("""\bwhen\s*\(""")
    .findAll(code)
    .mapNotNull { match ->
      val subjectEnd = closing(code, match.range.last, '(', ')') ?: return@mapNotNull null
      val bodyStart = code.indexOf('{', subjectEnd).takeIf { it >= 0 && code.substring(subjectEnd + 1, it).isBlank() }
      val bodyEnd = bodyStart?.let { closing(code, it, '{', '}') } ?: return@mapNotNull null
      val (type, member) =
        conditions(code.substring(bodyStart + 1, bodyEnd)).firstNotNullOfOrNull { condition ->
          qualified
            .findAll(condition)
            .firstOrNull { views[it.groupValues[1]]?.contains(it.groupValues[2]) == true }
            ?.let { it.groupValues[1] to it.groupValues[2] }
            ?: short.findAll(condition).firstNotNullOfOrNull { word -> imported[word.value]?.let { it to word.value } }
        } ?: return@mapNotNull null
      val line = code.substring(0, match.range.first).count { it == '\n' } + 1
      "$line: when names $type.$member, switch on .arm() and name $type$VIEW_SUFFIX.$member"
    }.toList()
}

/**
 * The branch conditions of a `when` body: for each `->` outside nested braces and parentheses, the text before it on
 * its line, plus the lines above it that end in a comma.
 */
private fun conditions(body: String): List<String> {
  val flat = StringBuilder(body.length)
  var braces = 0
  var parens = 0
  for (char in body) {
    when (char) {
      '{' -> braces++
      '}' -> braces--
      '(' -> parens++
      ')' -> parens--
    }
    flat.append(if (braces > 0 && char != '\n') ' ' else char)
  }
  val lines = flat.toString().lines()
  return lines.indices.mapNotNull { row ->
    val arrow = arrowAt(lines[row]) ?: return@mapNotNull null
    var condition = lines[row].substring(0, arrow)
    var above = row - 1
    while (above >= 0 && lines[above].trimEnd().endsWith(",")) {
      condition = lines[above] + " " + condition
      above--
    }
    condition
  }
}

private fun arrowAt(line: String): Int? {
  var parens = 0
  for (i in 0 until line.length - 1) {
    when (line[i]) {
      '(' -> parens++
      ')' -> parens--
      '-' -> if (parens == 0 && line[i + 1] == '>') return i
    }
  }
  return null
}

private fun closing(
  code: String,
  open: Int,
  opener: Char,
  closer: Char,
): Int? {
  var depth = 0
  for (i in open until code.length) {
    when (code[i]) {
      opener -> depth++
      closer -> if (--depth == 0) return i
    }
  }
  return null
}
