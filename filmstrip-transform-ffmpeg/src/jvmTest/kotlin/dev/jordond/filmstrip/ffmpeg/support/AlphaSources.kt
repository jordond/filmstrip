package dev.jordond.filmstrip.ffmpeg.support

import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal fun proRes4444Clip(
  width: Int,
  height: Int,
  red: Int,
  green: Int,
  blue: Int,
  alpha: Int,
  seconds: Int = 1,
): File = proRes4444Of("color=c=${lavfiColour(red, green, blue, alpha)}:s=${width}x$height:r=30:d=$seconds")

internal fun proRes4444TwoTone(
  width: Int,
  height: Int,
  left: Triple<Int, Int, Int>,
  right: Triple<Int, Int, Int>,
  alpha: Int,
): File {
  val half = width / 2
  val a = "color=c=${lavfiColour(left.first, left.second, left.third, alpha)}:s=${half}x$height:r=30:d=1[l]"
  val b = "color=c=${lavfiColour(right.first, right.second, right.third, alpha)}:s=${half}x$height:r=30:d=1[r]"
  return proRes4444Of("$a;$b;[l][r]hstack")
}

internal fun proRes4444HalfClear(
  width: Int,
  height: Int,
  colour: Triple<Int, Int, Int>,
): File {
  val half = width / 2
  val a = "color=c=${lavfiColour(colour.first, colour.second, colour.third, BYTE_MAX)}:s=${half}x$height:r=30:d=1[l]"
  val b = "color=c=${lavfiColour(0, 0, 0, 0)}:s=${half}x$height:r=30:d=1[r]"
  return proRes4444Of("$a;$b;[l][r]hstack")
}

internal fun vp9AlphaClip(
  width: Int,
  height: Int,
  red: Int,
  green: Int,
  blue: Int,
  alpha: Int,
  seconds: Int = 1,
): File =
  libvpxAlphaOf(
    "color=c=${lavfiColour(red, green, blue, alpha)}:s=${width}x$height:r=30:d=$seconds",
    listOf("-c:v", "libvpx-vp9", "-lossless", "1"),
  )

internal fun vp8AlphaClip(
  width: Int,
  height: Int,
  red: Int,
  green: Int,
  blue: Int,
  alpha: Int,
  seconds: Int = 1,
): File =
  libvpxAlphaOf(
    "color=c=${lavfiColour(red, green, blue, alpha)}:s=${width}x$height:r=30:d=$seconds",
    listOf("-c:v", "libvpx", "-crf", "4", "-b:v", "0"),
  )

private fun libvpxAlphaOf(
  graph: String,
  encoder: List<String>,
): File {
  val file = File.createTempFile("filmstrip-libvpx-alpha", ".webm").apply { deleteOnExit() }
  val encode =
    ProcessBuilder(
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "$graph,format=yuva420p") +
        encoder +
        listOf("-auto-alt-ref", "0", "-pix_fmt", "yuva420p", file.path),
    ).inheritIO().start()
  encode.waitFor() shouldBe 0
  return file
}

private fun lavfiColour(
  red: Int,
  green: Int,
  blue: Int,
  alpha: Int,
): String = "0x%02X%02X%02X@%.6f".format(red, green, blue, alpha / BYTE_MAX.toDouble())

private fun proRes4444Of(graph: String): File {
  val file = File.createTempFile("filmstrip-prores4444", ".mov").apply { deleteOnExit() }
  val encode =
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-hide_banner",
      "-loglevel",
      "error",
      "-f",
      "lavfi",
      "-i",
      "$graph,format=yuva444p12le",
      "-c:v",
      "prores_ks",
      "-profile:v",
      "4444",
      "-pix_fmt",
      "yuva444p12le",
      file.path,
    ).inheritIO().start()
  encode.waitFor() shouldBe 0
  return file
}

private const val BYTE_MAX = 255

@OptIn(ExperimentalEncodingApi::class)
internal fun hevcAlphaClip(encoded: String): File =
  File.createTempFile("filmstrip-hevc-alpha", ".mov").apply {
    deleteOnExit()
    writeBytes(Base64.decode(encoded))
  }
