package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.FilmstripError
import kotlinx.io.IOException

private const val INVALID_ARGUMENT = 234
private const val BAD_OPTION = 8
private const val SIGNAL_FLOOR = 128
private const val BYTE_RANGE = 256

private val DISK_FULL = listOf("No space left on device", "There is not enough space on the disk")

private const val PERMISSION_DENIED = "Permission denied"

internal fun classifyExit(
  exitCode: Int,
  stderr: String,
  sink: String,
  inputs: List<ResolvedInput> = emptyList(),
  missingSource: String? = null,
  sinkParentMissing: Boolean = false,
): FilmstripError {
  val message = stderr.ifBlank { "ffmpeg exited with $exitCode and wrote nothing to stderr." }
  val refused = stderr.contains(PERMISSION_DENIED)
  val refusedSource = if (refused) inputs.firstOrNull { stderr.refuses(it.path, "input") }?.source else null

  return when {
    exitCode == LIVE_FEED_FAILED -> FilmstripError.Underlying(null, message)
    isDiskFull(stderr) -> FilmstripError.InsufficientStorage(requiredBytes = null, message = message)
    refusedSource != null -> FilmstripError.SourceUnreadable(source = refusedSource, message = message)
    refused && stderr.refuses(sink, "output") -> FilmstripError.SinkUnwritable(sink = sink, message = message)
    missingSource != null -> FilmstripError.SourceUnreadable(source = missingSource, message = message)
    sinkParentMissing -> FilmstripError.SinkUnwritable(sink = sink, message = message)
    exitCode == SPAWN_FAILED -> FilmstripError.Underlying(exitCode, message)
    exitCode == BAD_OPTION -> FilmstripError.Underlying(exitCode, message)
    exitCode == INVALID_ARGUMENT -> FilmstripError.Underlying(exitCode, message)
    exitCode > SIGNAL_FLOOR -> FilmstripError.Underlying(exitCode - BYTE_RANGE, message)
    else -> FilmstripError.Underlying(exitCode, message)
  }
}

private fun String.refuses(
  path: String,
  side: String,
): Boolean {
  val named = "$path: $PERMISSION_DENIED"
  return lineSequence().any { it.endsWith(" $named") || it == "Error opening $side file $path." }
}

internal fun isDiskFull(text: String): Boolean = DISK_FULL.any { text.contains(it) }

internal class StderrTail(
  private val limit: Int = 64,
) {
  private val lines = ArrayDeque<String>()

  fun accept(line: String) {
    if (line.isBlank()) return
    lines.addLast(line)
    if (lines.size > limit) lines.removeFirst()
  }

  fun text(): String = lines.joinToString("\n")
}

internal fun scratchFailure(failure: IOException): FilmstripError {
  val message = failure.message ?: "$SCRATCH_UNWRITABLE $failure"
  return if (isDiskFull(message)) {
    FilmstripError.InsufficientStorage(requiredBytes = null, message = message)
  } else {
    FilmstripError.Underlying(null, message)
  }
}

internal fun unspawnablePump(failure: IOException): FilmstripError {
  val reason = failure.message?.trim()?.takeIf { it.isNotEmpty() }
  val message = if (reason == null) PUMP_UNSPAWNABLE else "$PUMP_UNSPAWNABLE $reason"
  return FilmstripError.Underlying(null, message)
}

internal const val SOURCE_GONE: String = "The source could not be found when the export started."

internal const val PUMP_UNSPAWNABLE: String = "The ffmpeg preview process could not be started."

private const val SCRATCH_UNWRITABLE = "The export's scratch directory could not be written."
