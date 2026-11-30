package dev.jordond.filmstrip.ffmpeg.internal.lowering

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.math.absoluteValue
import kotlin.time.Duration

/**
 * One file of a concat list.
 *
 * @property path The file, absolute, since ffmpeg reads a relative one against the list's own directory.
 * @property inpoint The file timestamp the entry seeks to, or null to open at the file's start.
 * @property outpoint The file timestamp the entry stops reading at, or null to read to the file's end.
 * @property duration How far the entry moves the list's clock on, or null for ffmpeg's own measure of the file.
 */
internal class ConcatEntry(
  val path: String,
  val inpoint: Duration? = null,
  val outpoint: Duration? = null,
  val duration: Duration? = null,
)

/**
 * The text of a concat list holding [entries] in order, for an input opened `-f concat -safe 0`.
 */
internal fun concatListText(entries: List<ConcatEntry>): String =
  buildString {
    append("ffconcat version 1.0\n")
    entries.forEach { entry ->
      append("file ").append(quoted(entry.path)).append('\n')
      entry.inpoint?.let { append("inpoint ").append(listSeconds(it)).append('\n') }
      entry.outpoint?.let { append("outpoint ").append(listSeconds(it)).append('\n') }
      entry.duration?.let { append("duration ").append(listSeconds(it)).append('\n') }
    }
  }

/**
 * [path] as a concat list can name it, absolute when it is a file on this machine and unchanged otherwise.
 */
internal fun listablePath(path: String): String =
  runCatching { SystemFileSystem.resolve(Path(path)).toString() }.getOrDefault(path)

/**
 * Whether a concat list can name [path]. A list is read a line at a time and has no way to write a line break inside
 * a name, which is ffmpeg's own limit.
 */
internal fun isListable(path: String): Boolean = path.none { it == '\n' || it == '\r' }

// A list quotes like a shell does: nothing is special inside single quotes, so a quote closes them, is written
// escaped, and opens them again.
private fun quoted(path: String): String = "'" + path.replace("'", "'\\''") + "'"

// Seconds to the microsecond with a sign, since a file's own timestamps can start below zero.
internal fun listSeconds(time: Duration): String {
  val micros = time.inWholeMicroseconds
  val sign = if (micros < 0) "-" else ""
  val whole = micros.absoluteValue / MICROS
  val fraction = (micros.absoluteValue % MICROS).toString().padStart(MICRO_DIGITS, '0')
  return "$sign$whole.$fraction"
}

private const val MICROS = 1_000_000L
private const val MICRO_DIGITS = 6
