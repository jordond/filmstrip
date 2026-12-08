package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_BITRATE
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration

internal const val FULL_CODE = 255.0
internal const val PLANE_TOLERANCE = 2

internal val PAN_EXPORT_SPEC = ExportSpec(videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))

internal val RAMP_COLUMNS = listOf(12, 40, 80, 120, 148)
internal val RAMP_ROWS = listOf(10, 45, 80)

internal fun slotTime(slot: Int): Duration = outputSlotTime(slot.toLong(), FrameRate.of(FILTER_RATE))

internal fun FilterFrames.rampClip(
  size: Size,
  effects: List<EffectSpec> = emptyList(),
): Clip = clipOfPicture(size.width, size.height, { x, y -> doubleArrayOf(x, y, 0.5) }, effects)

internal fun assertRamp(
  frame: Yuv420Frame,
  size: Size,
  region: NormalizedRect,
  where: String,
  flatGreen: Double? = null,
) {
  for (y in RAMP_ROWS) {
    for (x in RAMP_COLUMNS) {
      val luma = bt709(region, size, x + 0.5, y + 0.5, flatGreen)
      val chroma = bt709(region, size, x + 1.0, y + 1.0, flatGreen)
      val reads =
        listOf(
          Triple("Y", frame.luma(x, y), luma.y),
          Triple("Cb", frame.cb(x / 2, y / 2), chroma.cb),
          Triple("Cr", frame.cr(x / 2, y / 2), chroma.cr),
        )
      reads.forEach { (name, read, expected) ->
        withClue("$where at $x,$y read $name $read, expected $expected") {
          abs(read - expected).roundToInt() shouldBeLessThanOrEqual PLANE_TOLERANCE
        }
      }
    }
  }
}

private class PlaneCodes(
  val y: Double,
  val cb: Double,
  val cr: Double,
)

private fun bt709(
  region: NormalizedRect,
  size: Size,
  column: Double,
  row: Double,
  flatGreen: Double?,
): PlaneCodes {
  val red = region.left + column / size.width * region.width
  val green = flatGreen ?: (region.top + row / size.height * region.height)
  val luma = LUMA_RED * red + LUMA_GREEN * green + LUMA_BLUE * RAMP_BLUE
  return PlaneCodes(
    y = LUMA_FLOOR + LUMA_SPAN * luma,
    cb = CHROMA_MID + CHROMA_SPAN * (RAMP_BLUE - luma) / CB_DIVISOR,
    cr = CHROMA_MID + CHROMA_SPAN * (red - luma) / CR_DIVISOR,
  )
}

private const val RAMP_BLUE = 0.5
private const val LUMA_RED = 0.2126
private const val LUMA_GREEN = 0.7152
private const val LUMA_BLUE = 0.0722
private const val LUMA_FLOOR = 16.0
private const val LUMA_SPAN = 219.0
private const val CHROMA_MID = 128.0
private const val CHROMA_SPAN = 224.0
private const val CB_DIVISOR = 1.8556
private const val CR_DIVISOR = 1.5748

internal fun FilterFrames.rgbaRampClip(
  size: Size,
  effects: List<EffectSpec> = emptyList(),
): Clip {
  val image = imageOf(size.width, size.height) { x, y -> doubleArrayOf(x, y, 0.5) }
  val argb = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
  argb.graphics.drawImage(image, 0, 0, null)
  val still = File.createTempFile("kenburns-rgba", ".png").apply { deleteOnExit() }
  ImageIO.write(argb, "png", still)
  val video = File.createTempFile("kenburns-rgba", ".mov").apply { deleteOnExit() }
  val encode =
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-hide_banner",
      "-loglevel",
      "error",
      "-loop",
      "1",
      "-i",
      still.path,
      "-t",
      "2",
      "-r",
      "$FILTER_RATE",
      "-c:v",
      "png",
      "-pix_fmt",
      "rgba",
      video.path,
    ).inheritIO().start()
  encode.waitFor() shouldBe 0
  return Clip(MediaSource.ofPath(video.path), effects = effects)
}
