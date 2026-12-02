package dev.jordond.filmstrip.sample.ui

import dev.jordond.filmstrip.compose.ui.FilmstripTimelineDefaults
import dev.jordond.filmstrip.media.FrameRate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

public fun Duration.asClock(): String =
  FilmstripTimelineDefaults.clockLabel(this, if (this >= 1.hours) 1.seconds else 100.milliseconds)

public fun timecode(
  seconds: Double,
  fps: FrameRate?,
): String {
  val rate = fps?.toDouble() ?: UNKNOWN_FRAME_RATE
  val position = seconds.coerceAtLeast(0.0)
  val whole = floor(position + FRAME_TOLERANCE / rate).toLong()
  val frames = floor((position - whole) * rate + FRAME_TOLERANCE).toInt().coerceIn(0, ceil(rate).toInt() - 1)
  val hours = whole / 3_600
  val minutes = whole / 60 % 60
  return "${hours.pad()}:${minutes.pad()}:${(whole % 60).pad()}:${frames.toLong().pad()}"
}

public fun formatBytes(bytes: Long): String {
  val mb = bytes / 1_000_000.0
  return when {
    mb >= 1000 -> "${((mb / 100).roundToInt() / 10.0)} GB"
    mb < 1 -> "${(bytes / 1_000.0).roundToInt()} KB"
    else -> "${mb.roundToInt()} MB"
  }
}

public fun formatPercent(value: Float): String = "${(value * 100).roundToInt()}%"

public fun formatDegrees(value: Float): String = "${value.roundToInt()}°"

public fun formatFraction(value: Float): String {
  val hundredths = (abs(value) * 100).roundToInt()
  val sign = if (value < 0f) "-" else ""
  return "$sign${hundredths / 100}.${(hundredths % 100).pad()}"
}

private fun Int.pad(): String = if (this < 10) "0$this" else "$this"

private fun Long.pad(): String = if (this < 10) "0$this" else "$this"

private const val UNKNOWN_FRAME_RATE = 30.0
private const val FRAME_TOLERANCE = 0.001
