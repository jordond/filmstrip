package dev.jordond.filmstrip.convention

enum class CommentLanguage {
  Kotlin,
  Swift,
  TypeScript,
}

fun languageOf(fileName: String): CommentLanguage? =
  when (fileName.substringAfterLast('.', "")) {
    "kt", "kts" -> CommentLanguage.Kotlin
    "swift" -> CommentLanguage.Swift
    "ts" -> CommentLanguage.TypeScript
    else -> null
  }

data class SourceComment(
  val firstLine: Int,
  val lastLine: Int,
  val kind: Kind,
  val text: String,
  val start: Int = 0,
  val end: Int = start + text.length,
) {
  enum class Kind {
    Line,
    Block,
    Doc,
  }

  val lineCount: Int get() = lastLine - firstLine + 1
}

class ScannedSource(
  val comments: List<SourceComment>,
  val code: String,
)

fun scanSource(
  text: String,
  language: CommentLanguage,
): ScannedSource = SourceScanner(text, language).scan()

fun sourceComments(
  text: String,
  language: CommentLanguage,
): List<SourceComment> = scanSource(text, language).comments

private class SourceScanner(
  private val text: String,
  private val language: CommentLanguage,
) {
  private val code = StringBuilder(text)
  private val comments = mutableListOf<SourceComment>()
  private var index = 0
  private var line = 1
  private var lastSignificant: Char? = null

  fun scan(): ScannedSource {
    scanCode(inTemplate = false)
    return ScannedSource(comments, code.toString())
  }

  private fun peek(offset: Int = 0): Char? = text.getOrNull(index + offset)

  private fun startsWith(token: String): Boolean = text.startsWith(token, index)

  private fun advance() {
    if (text[index] == '\n') line++
    index++
  }

  private fun blank(from: Int) {
    for (i in from until index) if (code[i] != '\n') code[i] = ' '
  }

  private fun scanCode(inTemplate: Boolean) {
    var depth = 0
    while (index < text.length) {
      val c = text[index]
      when {
        startsWith("//") -> {
          lineComment()
        }
        startsWith("/*") -> {
          blockComment()
        }
        language != CommentLanguage.TypeScript && startsWith("\"\"\"") -> {
          rawString()
        }
        c == '"' -> {
          quoted('"', templates = language == CommentLanguage.Kotlin)
        }
        c == '\'' && language == CommentLanguage.TypeScript -> {
          quoted('\'', templates = false)
        }
        c == '\'' && language == CommentLanguage.Kotlin -> {
          charLiteral()
        }
        c == '`' && language == CommentLanguage.TypeScript -> {
          templateLiteral()
        }
        c == '/' && language == CommentLanguage.TypeScript && regexMayStart() -> {
          regexLiteral()
        }
        else -> {
          if (c == '{') depth++
          if (c == '}') {
            if (inTemplate && depth == 0) {
              advance()
              return
            }
            depth--
          }
          if (!c.isWhitespace()) lastSignificant = c
          advance()
        }
      }
    }
  }

  private fun lineComment() {
    val start = index
    val startLine = line
    while (index < text.length && text[index] != '\n') advance()
    comments += SourceComment(startLine, startLine, SourceComment.Kind.Line, text.substring(start, index), start)
    blank(start)
  }

  private fun blockComment() {
    val start = index
    val startLine = line
    val kind =
      if (startsWith("/**") && !startsWith("/**/")) SourceComment.Kind.Doc else SourceComment.Kind.Block
    index += 2
    var depth = 1
    while (index < text.length && depth > 0) {
      when {
        startsWith("*/") -> {
          index += 2
          depth--
        }
        language != CommentLanguage.TypeScript && startsWith("/*") -> {
          index += 2
          depth++
        }
        else -> {
          advance()
        }
      }
    }
    comments += SourceComment(startLine, line, kind, text.substring(start, index), start)
    blank(start)
  }

  private fun rawString() {
    index += 3
    var bodyStart = index
    while (index < text.length) {
      when {
        startsWith("\"\"\"") -> {
          blank(bodyStart)
          while (peek() == '"') index++
          lastSignificant = '"'
          return
        }
        language == CommentLanguage.Kotlin && startsWith("\${") -> {
          blank(bodyStart)
          index += 2
          scanCode(inTemplate = true)
          bodyStart = index
        }
        language == CommentLanguage.Swift && startsWith("\\(") -> {
          blank(bodyStart)
          swiftInterpolation()
          bodyStart = index
        }
        else -> {
          advance()
        }
      }
    }
    blank(bodyStart)
  }

  private fun quoted(
    quote: Char,
    templates: Boolean,
  ) {
    index++
    var bodyStart = index
    while (index < text.length) {
      val c = text[index]
      when {
        c == '\\' && language == CommentLanguage.Swift && peek(1) == '(' -> {
          blank(bodyStart)
          swiftInterpolation()
          bodyStart = index
        }
        c == '\\' -> {
          advance()
          if (index < text.length) advance()
        }
        c == quote -> {
          blank(bodyStart)
          index++
          lastSignificant = quote
          return
        }
        c == '\n' -> {
          blank(bodyStart)
          return
        }
        templates && startsWith("\${") -> {
          blank(bodyStart)
          index += 2
          scanCode(inTemplate = true)
          bodyStart = index
        }
        else -> {
          advance()
        }
      }
    }
    blank(bodyStart)
  }

  private fun swiftInterpolation() {
    index += 2
    var depth = 1
    while (index < text.length && depth > 0) {
      when (text[index]) {
        '(' -> depth++
        ')' -> depth--
      }
      advance()
    }
  }

  private fun charLiteral() {
    index++
    val bodyStart = index
    while (index < text.length && text[index] != '\'' && text[index] != '\n') {
      if (text[index] == '\\') advance()
      if (index < text.length) advance()
    }
    blank(bodyStart)
    if (peek() == '\'') index++
    lastSignificant = '\''
  }

  private fun templateLiteral() {
    index++
    var bodyStart = index
    while (index < text.length) {
      val c = text[index]
      when {
        c == '\\' -> {
          advance()
          if (index < text.length) advance()
        }
        c == '`' -> {
          blank(bodyStart)
          index++
          lastSignificant = '`'
          return
        }
        startsWith("\${") -> {
          blank(bodyStart)
          index += 2
          scanCode(inTemplate = true)
          bodyStart = index
        }
        else -> {
          advance()
        }
      }
    }
    blank(bodyStart)
  }

  private fun regexMayStart(): Boolean {
    val previous = lastSignificant ?: return true
    return previous in "(,=:[!&|?{};+-*%<>~^"
  }

  private fun regexLiteral() {
    index++
    val bodyStart = index
    var inClass = false
    while (index < text.length && text[index] != '\n') {
      val c = text[index]
      when {
        c == '\\' && peek(1) != '\n' -> {
          index++
        }
        c == '[' -> {
          inClass = true
        }
        c == ']' -> {
          inClass = false
        }
        c == '/' && !inClass -> {
          blank(bodyStart)
          index++
          while (peek()?.isLetter() == true) index++
          lastSignificant = '/'
          return
        }
      }
      index++
    }
    blank(bodyStart)
  }
}

fun withoutComments(
  text: String,
  comments: List<SourceComment>,
): String {
  val out = StringBuilder(text)
  comments.sortedByDescending { it.start }.forEach { comment ->
    val lineStart = out.lastIndexOf("\n", comment.start - 1) + 1
    val lineEnd = out.indexOf("\n", comment.end).let { if (it < 0) out.length else it }
    val before = out.substring(lineStart, comment.start)
    val after = out.substring(comment.end, lineEnd)
    val beforeSpace = before.length - before.trimEnd().length
    val afterSpace = after.length - after.trimStart().length
    when {
      before.isBlank() && after.isBlank() -> deleteLine(out, lineStart, lineEnd)
      before.isBlank() -> out.delete(comment.start, comment.end + afterSpace)
      after.isBlank() -> out.delete(comment.start - beforeSpace, lineEnd)
      beforeSpace > 0 -> out.delete(comment.start - beforeSpace, comment.end)
      else -> out.delete(comment.start, comment.end + afterSpace)
    }
  }
  return out.toString()
}

private fun deleteLine(
  out: StringBuilder,
  lineStart: Int,
  lineEnd: Int,
) {
  val removeEnd = if (lineEnd < out.length) lineEnd + 1 else lineEnd
  val previousStart = if (lineStart == 0) -1 else out.lastIndexOf("\n", lineStart - 2) + 1
  val previousBlank = previousStart >= 0 && out.substring(previousStart, lineStart - 1).isBlank()
  val nextEnd = out.indexOf("\n", removeEnd).let { if (it < 0) out.length else it }
  val nextBlank = removeEnd < out.length && out.substring(removeEnd, nextEnd).isBlank()
  val atEnd = removeEnd >= out.length
  when {
    previousBlank && (nextBlank || atEnd) -> out.delete(previousStart, removeEnd)
    lineStart == 0 && nextBlank -> out.delete(0, minOf(nextEnd + 1, out.length))
    else -> out.delete(lineStart, removeEnd)
  }
}
