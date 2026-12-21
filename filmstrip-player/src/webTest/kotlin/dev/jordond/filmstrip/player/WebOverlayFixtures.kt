package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.TestFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlin.math.abs
import kotlin.math.roundToInt

internal val BADGE_SIZE: Size = Size(26, 12)

internal val BADGE_COLOR: ArgbColor = AuthoredColors.MID_GREEN

internal val BADGE: ImageSource by lazy { ImageSource.ofBytes(OverlayPixels.pngOf(BADGE_SIZE, BADGE_COLOR.argb)) }

internal data class Rgb(
  val red: Int,
  val green: Int,
  val blue: Int,
) {
  fun towards(
    overlay: Rgb,
    opacity: Float,
  ): Rgb =
    Rgb(
      OverlayPixels.sourceOver(red, overlay.red, opacity),
      OverlayPixels.sourceOver(green, overlay.green, opacity),
      OverlayPixels.sourceOver(blue, overlay.blue, opacity),
    )

  companion object {
    fun of(argb: Int): Rgb {
      val (red, green, blue) = AuthoredColors.channelsOf(argb)
      return Rgb(red, green, blue)
    }
  }
}

internal fun TestFrame.around(rect: NormalizedRect): Rgb {
  val column = ((rect.left + rect.right) / 2 * size.width).toInt()
  val row = ((rect.top + rect.bottom) / 2 * size.height).toInt()
  val samples =
    (-1..1).flatMap { dy ->
      (-1..1).map { dx ->
        val offset = ((row + dy) * size.width + column + dx) * RGBA_CHANNELS
        Rgb(pixels[offset].unsignedCode, pixels[offset + 1].unsignedCode, pixels[offset + 2].unsignedCode)
      }
    }
  return Rgb(
    samples.map { it.red }.average().roundToInt(),
    samples.map { it.green }.average().roundToInt(),
    samples.map { it.blue }.average().roundToInt(),
  )
}

internal fun assertReads(
  expected: Rgb,
  drawn: Rgb,
  what: String,
  tolerance: Float = AuthoredColors.TOLERANCE,
) {
  val off = maxOf(abs(drawn.red - expected.red), abs(drawn.green - expected.green), abs(drawn.blue - expected.blue))
  withClue("$what read $drawn, where $expected was expected within $tolerance") { (off <= tolerance).shouldBeTrue() }
}

private val Byte.unsignedCode: Int get() = toInt() and BYTE

private const val RGBA_CHANNELS = 4
private const val BYTE = 0xFF
