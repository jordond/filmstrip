package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal val SYNC_SAMPLE_WINDOW: Duration = 10.seconds

internal fun syncSampleArguments(
  toolchain: Toolchain,
  path: String,
  at: Duration,
): List<String> {
  val from = (at - SYNC_SAMPLE_WINDOW).coerceAtLeast(Duration.ZERO)
  return listOf(
    toolchain.ffprobe,
    "-v",
    "error",
    "-select_streams",
    "v:0",
    "-skip_frame",
    "nokey",
    "-show_entries",
    "frame=pts_time",
    "-of",
    "csv=p=0",
    "-read_intervals",
    "${from.printedSeconds}%${at.printedSeconds}",
    path,
  )
}

internal fun parseSyncSample(
  output: String,
  at: Duration,
): Duration? =
  output
    .lineSequence()
    .mapNotNull { it.substringBefore(',').trim().toDoubleOrNull() }
    .map { it.seconds }
    .filter { it <= at }
    .maxOrNull()

private val Duration.printedSeconds: String get() = formatSeconds(toDouble(DurationUnit.SECONDS))
