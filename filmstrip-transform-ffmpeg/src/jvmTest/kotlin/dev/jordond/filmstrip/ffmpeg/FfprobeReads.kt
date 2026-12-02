package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * Writes a four second 320x240 gray clip with stereo pink noise, which ffmpeg's AAC encoder spends its full rate on.
 */
internal fun noiseClip(): File {
  val clip = File.createTempFile("filmstrip-noise", ".mp4").also { it.delete() }
  ProcessBuilder(
    hostFfmpeg,
    "-y",
    "-v",
    "error",
    "-f",
    "lavfi",
    "-i",
    "color=c=gray:s=320x240:r=30:d=4",
    "-f",
    "lavfi",
    "-i",
    "anoisesrc=d=4:c=pink:r=48000",
    "-ac",
    "2",
    "-c:v",
    "libx264",
    "-c:a",
    "aac",
    "-b:a",
    "320k",
    clip.path,
  ).inheritIO().start().waitFor() shouldBe 0
  return clip
}

internal fun probeStreamTag(
  path: String,
  tag: String,
): String = probeEntries(path, "stream_tags=$tag")

internal fun probeField(
  path: String,
  field: String,
  streams: String = "v",
): String = probeEntries(path, "stream=$field", streams)

internal fun probeEntries(
  path: String,
  entries: String,
  streams: String = "v",
): String {
  val process =
    ProcessBuilder(
      hostFfprobe,
      "-v",
      "error",
      "-select_streams",
      streams,
      "-show_entries",
      entries,
      "-of",
      "csv=p=0",
      path,
    ).start()
  val output = process.inputReader().readText()
  process.waitFor()
  return output.trim()
}
