package dev.jordond.filmstrip.diagnostics

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource

/**
 * Reduces a path or URI to `clip-<hash>.<extension>`.
 *
 * The extension is kept because it matters for a container bug, and the hash keeps two different sources apart
 * without saying what either one is. The hash is of the whole location, so the same location always reads the same.
 *
 * @param location A path or URI.
 * @return The redacted name, without an extension when the last segment has none.
 */
@InternalFilmstripApi
public fun redactLocation(location: String): String {
  val name = location.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
  val extension = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
  val hash = location.hashCode().toUInt().toString(HEX)
  return if (extension == null) "clip-$hash" else "clip-$hash.$extension"
}

/**
 * Rewrites every path and URI inside [text] with [redactLocation].
 *
 * A URI with a scheme, an absolute POSIX path of two or more segments, a home-relative path and a Windows drive path
 * are rewritten. A bare file name or a relative fragment like `a/b` is left as it is, since it says nothing about
 * where the caller keeps their files.
 *
 * @param text Free text such as an error message.
 * @return [text] with every location replaced.
 */
@InternalFilmstripApi
public fun redactLocations(text: String): String =
  LOCATION.replace(text) { match -> match.groupValues[1] + redactLocation(match.groupValues[2]) }

/**
 * Reads a [Throwable] and every cause under it as one line each, outermost first.
 *
 * A line is the class's simple name then its message, which is redacted with [redactLocations]. A cause that points
 * back up the chain ends it, and the chain is cut after eight levels.
 *
 * @param throwable The outermost exception.
 * @return One line per level.
 */
@InternalFilmstripApi
public fun causeChainOf(throwable: Throwable): List<String> =
  chainOf(throwable) { it.cause }.map { level ->
    val name = level::class.simpleName ?: "Throwable"
    val message = level.message?.takeIf { it.isNotBlank() }?.let(::redactLocations)
    if (message == null) name else "$name: $message"
  }

/**
 * Reads the top stack frames of the deepest cause under [throwable], innermost call first.
 *
 * The deepest cause is the last level [causeChainOf] reads. A JVM frame like `a.B.run(B.kt:12)` reads as `a.B.run:12`,
 * and one with no line number as `a.B.run`. A frame in another form is kept as the platform prints it. Every frame is
 * redacted with [redactLocations], and at most five are read.
 *
 * @param throwable The outermost exception.
 * @return One line per frame, empty when the platform recorded none.
 */
@InternalFilmstripApi
public fun rootFramesOf(throwable: Throwable): List<String> {
  val root = chainOf(throwable) { it.cause }.last()
  return root
    .stackTraceToString()
    .removePrefix(root.toString())
    .lineSequence()
    .map { it.trim() }
    .takeWhile { !it.startsWith(CAUSED_BY) && !it.startsWith(SUPPRESSED) }
    .filter { it.startsWith(FRAME_PREFIX) }
    .take(MAX_ROOT_FRAMES)
    .map { redactLocations(frameOf(it.removePrefix(FRAME_PREFIX))) }
    .toList()
}

private fun frameOf(text: String): String {
  val match = JVM_FRAME.matchEntire(text) ?: return text
  val line = match.groupValues[2].substringAfterLast(':', "").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
  return if (line == null) match.groupValues[1] else "${match.groupValues[1]}:$line"
}

/**
 * Walks a chain of errors from [outermost] down through [next], outermost first.
 *
 * A level equal to one already read ends the chain, and the chain is cut after eight levels. A backend whose platform
 * error is not a [Throwable] reads its own chain through this, so every chain is cut the same way.
 *
 * @param outermost The error the platform reported.
 * @param next The level under one, or null at the bottom.
 * @return Every level read.
 */
@InternalFilmstripApi
public fun <T : Any> chainOf(
  outermost: T,
  next: (T) -> T?,
): List<T> {
  val seen = mutableListOf<T>()
  var current: T? = outermost
  while (current != null && seen.none { it == current } && seen.size < MAX_CAUSES) {
    seen += current
    current = next(current)
  }
  return seen
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun Composition.redactedSources(): List<String> =
  tracks.flatMap { track -> track.clips.map { it.source.redactedName() } }

@OptIn(ExperimentalFilmstripApi::class)
private fun MediaSource.redactedName(): String =
  when (val arm = this) {
    is MediaSource.Path -> redactLocation(arm.path)
    is MediaSource.Uri -> redactLocation(arm.uri)
    is MediaSource.Bytes -> "bytes-${arm.size}"
    is MediaSource.Image -> "image-${arm.image.redactedName()}"
    is MediaSource.Solid -> "solid"
  }

private fun ImageSource.redactedName(): String =
  when (val arm = this) {
    is ImageSource.Path -> redactLocation(arm.path)
    is ImageSource.Uri -> redactLocation(arm.uri)
    is ImageSource.Bytes -> "bytes-${arm.size}"
  }

internal const val MAX_CAUSES: Int = 8

internal val MAX_ROOT_FRAMES: Int = 5

private const val FRAME_PREFIX = "at "

private const val CAUSED_BY = "Caused by:"

private const val SUPPRESSED = "Suppressed:"

private val JVM_FRAME = Regex("""([^\s()]+)\(([^()]*)\)""")

private const val HEX = 16

private const val TAIL = """[^\s'"<>()]*[^\s'"<>().,;:]"""

private val LOCATION =
  Regex(
    """(^|[\s'"(\[=:,])(""" +
      listOf(
        """[A-Za-z][A-Za-z0-9+.-]*://$TAIL""",
        """~/$TAIL""",
        """[A-Za-z]:\\$TAIL""",
        """/[^\s/'"<>():]+(?:/[^\s/'"<>():]+)*/[^\s/'"<>():]*[^\s/'"<>().,;:]""",
      ).joinToString("|") + ")",
  )
