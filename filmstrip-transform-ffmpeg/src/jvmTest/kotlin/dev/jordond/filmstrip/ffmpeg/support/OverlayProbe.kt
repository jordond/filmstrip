package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.CHANNEL_DRIFT
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.PROBE_SIDE
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.geometry.containScale
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal object OverlayConstants {
  const val OVERLAY_COLOR = 0xFFE67814.toInt()
  val BAR_FILL = ArgbColor(0xFF2050A0)

  val OVERLAY_SIZE = Size(64, 64)

  const val PROBE_SIDE = 8

  const val SIGNAL_DRIFT = 0.05f

  const val FULL_SCALE = 255f

  const val CHANNEL_DRIFT = (SIGNAL_DRIFT * FULL_SCALE).toInt()
}

internal fun containedRect(
  source: Size,
  frame: Size,
): NormalizedRect {
  val scale = containScale(source, frame)
  val width = source.width * scale / frame.width
  val height = source.height * scale / frame.height
  val left = (1f - width) / 2
  val top = (1f - height) / 2
  return NormalizedRect(left = left, top = top, right = left + width, bottom = top + height)
}

internal fun channelsOf(argb: Int): Triple<Int, Int, Int> =
  Triple(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)

internal fun Triple<Int, Int, Int>.isNear(
  expected: Triple<Int, Int, Int>,
  drift: Int = CHANNEL_DRIFT,
): Boolean = toList().zip(expected.toList()).all { (got, want) -> abs(got - want) <= drift }

internal fun assertNear(
  read: Triple<Int, Int, Int>,
  expected: Triple<Int, Int, Int>,
  what: String,
) {
  withClue("$what read $read, expected $expected") { read.isNear(expected).shouldBeTrue() }
}

internal fun pngOf(
  argb: Int,
  size: Size,
): ByteArray {
  val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
  val graphics = image.createGraphics()
  graphics.color = Color(argb, true)
  graphics.fillRect(0, 0, size.width, size.height)
  graphics.dispose()
  return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
}

internal fun tenBitCodesAt(
  file: File,
  probe: Pair<Int, Int>,
  at: Duration = Duration.ZERO,
): IntArray {
  val seek = if (at > Duration.ZERO) listOf("-ss", formatSeconds(at.toDouble(DurationUnit.SECONDS))) else emptyList()
  val x = probe.first - PROBE_SIDE / 2
  val y = probe.second - PROBE_SIDE / 2
  val process =
    ProcessBuilder(
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error") + seek +
        listOf(
          "-i",
          file.absolutePath,
          "-vf",
          "crop=$PROBE_SIDE:$PROBE_SIDE:$x:$y",
          "-vframes",
          "1",
          "-f",
          "rawvideo",
          "-pix_fmt",
          "yuv420p10le",
          "-",
        ),
    ).start()
  val bytes = process.inputStream.readAllBytes()
  process.waitFor()
  val lumaSamples = PROBE_SIDE * PROBE_SIDE
  val chromaSamples = lumaSamples / 4
  withClue("ffmpeg read ${bytes.size} bytes of $file") {
    (bytes.size >= (lumaSamples + chromaSamples * 2) * 2).shouldBeTrue()
  }

  fun mean(
    from: Int,
    count: Int,
  ): Int =
    (from until from + count)
      .sumOf { sample -> (bytes[sample * 2].toInt() and 0xFF) or ((bytes[sample * 2 + 1].toInt() and 0xFF) shl 8) }
      .div(count.toFloat())
      .roundToInt()

  return intArrayOf(
    mean(0, lumaSamples),
    mean(lumaSamples, chromaSamples),
    mean(lumaSamples + chromaSamples, chromaSamples),
  )
}
