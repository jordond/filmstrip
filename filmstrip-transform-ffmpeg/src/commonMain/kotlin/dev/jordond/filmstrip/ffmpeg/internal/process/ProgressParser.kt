package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.export.ExportStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class ProgressParser(
  private val totalMicros: Long,
) {
  private var outTimeMicros: Long? = null
  private var speed: Double? = null
  private var highestFraction = 0f

  fun accept(line: String): ExportStatus.Progress? {
    val key = line.substringBefore('=', missingDelimiterValue = "").trim()
    val value = line.substringAfter('=', missingDelimiterValue = "").trim()
    if (key.isEmpty()) return null

    when (key) {
      "out_time_us" -> outTimeMicros = value.toLongOrNull()
      "speed" -> speed = value.removeSuffix("x").toDoubleOrNull()
      "progress" -> return snapshot(ended = value == END)
    }
    return null
  }

  private fun snapshot(ended: Boolean): ExportStatus.Progress {
    val position = outTimeMicros
    val fraction =
      when {
        ended -> 1f
        totalMicros <= 0L || position == null -> highestFraction
        else -> (position.toFloat() / totalMicros.toFloat()).coerceIn(0f, 1f)
      }
    highestFraction = maxOf(highestFraction, fraction)

    return ExportStatus.Progress(
      fraction = highestFraction,
      position = position?.microseconds,
      estimatedRemaining = remaining(position),
    )
  }

  private fun remaining(position: Long?): Duration? {
    val rate = speed?.takeIf { it > 0.0 } ?: return null
    val done = position ?: return null
    if (totalMicros <= 0L) return null
    val left = (totalMicros - done).coerceAtLeast(0L)
    return (left / rate).microseconds
  }

  private companion object {
    const val END = "end"
  }
}
