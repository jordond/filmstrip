package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.transform.internal.copy.COPY_PACKET_MARGIN
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.MAX_COPY_PACKET_RATE
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal fun copyPacketArguments(
  toolchain: Toolchain,
  path: String,
  from: Duration,
  to: Duration,
): List<String> =
  listOf(
    toolchain.ffprobe,
    "-v",
    "error",
    "-select_streams",
    "v:0",
    "-show_entries",
    "packet=pts_time,flags",
    "-of",
    "csv=p=0",
    "-read_intervals",
    "${from.printedSeconds}%${(to + COPY_PACKET_MARGIN).printedSeconds}",
    path,
  )

internal fun parseCopyPacket(line: String): CopyPacket? {
  if (line.isBlank()) return null
  val fields = line.split(',')
  return CopyPacket(
    pts = fields[0].trim().toDoubleOrNull()?.seconds ?: Duration.INFINITE,
    key = fields.getOrNull(1)?.startsWith(KEY_FLAG) == true,
  )
}

internal fun packetCapReason(
  cap: Int,
  from: Duration,
  to: Duration,
): String =
  "ffprobe listed more than $cap video packets between ${from.printedSeconds} s and " +
    "${(to + COPY_PACKET_MARGIN).printedSeconds} s, past the $MAX_COPY_PACKET_RATE fps a copy reads its packets at."

internal const val UNLISTED_PACKETS: String =
  "ffprobe could not list the source's video packets over the copy's window, and a copy that ends before its " +
    "source does counts the video it keeps by them."

private const val KEY_FLAG = 'K'

private val Duration.printedSeconds: String get() = formatSeconds(toDouble(DurationUnit.SECONDS))
