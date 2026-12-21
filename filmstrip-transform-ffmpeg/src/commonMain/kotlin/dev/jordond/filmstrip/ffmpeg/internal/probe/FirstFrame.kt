package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain

internal fun firstFrameArguments(
  toolchain: Toolchain,
  path: String,
): List<String> =
  listOf(
    toolchain.ffprobe,
    "-v",
    "warning",
    "-select_streams",
    "v:0",
    "-read_intervals",
    "%+#$FIRST_FRAME_PACKETS",
    "-count_frames",
    "-show_entries",
    "stream=nb_read_frames",
    "-of",
    "default=nw=1:nk=1",
    path,
  )

internal fun parseFirstFrame(
  stdout: String,
  stderr: String,
): FirstFrame =
  when {
    NO_DECODER in stderr -> FirstFrame.NoDecoder
    stdout.lineSequence().mapNotNull { it.trim().toIntOrNull() }.any { it > 0 } -> FirstFrame.Decodes
    else -> FirstFrame.Damaged
  }

internal fun layeredFirstFrameArguments(
  toolchain: Toolchain,
  path: String,
): List<String> =
  listOf(
    toolchain.ffmpeg,
    "-v",
    "info",
    "-i",
    path,
    "-map",
    "0:v:0",
    "-frames:v",
    "1",
    "-vf",
    "showinfo",
    "-f",
    "null",
    "-",
  )

internal fun parseLayeredFirstFrame(
  stdout: String,
  stderr: String,
): FirstFrame {
  val format = SHOWINFO_FORMAT.find(stderr)?.groupValues?.get(1)
  return when {
    HEVC_DECODER_MISSING in stderr -> FirstFrame.NoDecoder
    format == null -> FirstFrame.Damaged
    ALPHA_FORMATS.containsMatchIn(format) -> FirstFrame.DecodesWithAlpha
    else -> FirstFrame.Decodes
  }
}

internal enum class FirstFrame { Decodes, DecodesWithAlpha, Damaged, NoDecoder }

private const val HEVC_DECODER_MISSING = "Decoder (codec hevc) not found"
private val SHOWINFO_FORMAT = Regex("""Parsed_showinfo\S* @ \S+\] n:.*? fmt:(\S+)""")
private const val NO_DECODER = "Unsupported codec with id"
private const val FIRST_FRAME_PACKETS = 4
