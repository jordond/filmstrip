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

internal enum class FirstFrame { Decodes, Damaged, NoDecoder }

private const val NO_DECODER = "Unsupported codec with id"
private const val FIRST_FRAME_PACKETS = 4
