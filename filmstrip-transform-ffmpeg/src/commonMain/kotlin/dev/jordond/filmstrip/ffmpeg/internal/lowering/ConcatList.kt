package dev.jordond.filmstrip.ffmpeg.internal.lowering

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.math.absoluteValue
import kotlin.time.Duration

internal class ConcatEntry(
  val path: String,
  val inpoint: Duration? = null,
  val outpoint: Duration? = null,
  val duration: Duration? = null,
)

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

internal fun listablePath(path: String): String =
  runCatching { SystemFileSystem.resolve(Path(path)).toString() }.getOrDefault(path)

internal fun isListable(path: String): Boolean = path.none { it == '\n' || it == '\r' }

private fun quoted(path: String): String = "'" + path.replace("'", "'\\''") + "'"

internal fun listSeconds(time: Duration): String {
  val micros = time.inWholeMicroseconds
  val sign = if (micros < 0) "-" else ""
  val whole = micros.absoluteValue / MICROS
  val fraction = (micros.absoluteValue % MICROS).toString().padStart(MICRO_DIGITS, '0')
  return "$sign$whole.$fraction"
}

private const val MICROS = 1_000_000L
private const val MICRO_DIGITS = 6
