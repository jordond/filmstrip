package dev.jordond.filmstrip.ffmpeg.picture

import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.pictureCodesFor
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.StoredSamples
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.ffmpeg.internal.picture.canvasTexels
import dev.jordond.filmstrip.ffmpeg.internal.picture.overlayAssembly
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.heif.HeifCanvasFill
import dev.jordond.filmstrip.picture.heif.HeifOverlay
import dev.jordond.filmstrip.picture.heif.HeifOverlayInput
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.AvifColorPictures
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.HeifOverlays
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test

/**
 * AVIF stills whose primary item is an `iovl` of inputs deeper than eight bits, decoded by this ffmpeg.
 *
 * Each canvas is two inputs wide with one twelve-bit still at its left, so the right half shows the fill. A texel the
 * input covers holds the sixteen-bit codes the still alone decodes to, and one it does not holds the fill's own
 * sixteen-bit codes.
 */
class FfmpegPictureOverlayDeepMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a twelve bit overlay keeps the sixteen bit codes its input and its fill land at`() {
    if (!fixture.available()) return
    val picture = AvifColorPictures.twelveBit(NCLX)
    val side = picture.thumbnail().size.width
    val bytes = overlay(FILL + WIDE)
    val drawn = decodedBy(decoder, bytes)
    val input = texel(drawn, side / 2, side / 2)
    withClue("the input, as the still alone lands") {
      input shouldBe texel(decodedBy(decoder, picture.bytes()), side / 2, side / 2)
    }
    withClue("the input $input holds a code no eight-bit sample widens to") {
      input.take(RGB).count { it % WIDE_PER_BYTE != 0 } shouldNotBe 0
    }
    val coding = pictureYcbcrCoding(picture.bytes()).shouldNotBeNull()
    val (y, cb, cr) = AvifColorPictures.TWELVE_BIT_YCBCR
    val exact =
      ycbcrReading(coding.matrix, coding.primaries, coding.transfer)
        .evaluator(TWELVE_BITS, coding.fullRange)
        .rgb(y, cb, cr)
        .map { (it * WIDE).roundToInt() }
    for (channel in 0 until RGB) {
      withClue("channel $channel of $input against core's $exact") {
        abs(input[channel] - exact[channel]) shouldBeLessThanOrEqual WIDE_SHORTFALL
      }
    }
    val (red, green, blue) = FILL
    val fill = pictureCodesFor(red, green, blue, pictureColor(bytes)).toList()
    withClue("the fill") { texel(drawn, side + side / 2, side / 2) shouldBe fill + WIDE }
  }

  @Test
  fun `a translucent fill beside a twelve bit input keeps its sixteen bit alpha`() {
    if (!fixture.available()) return
    val side =
      AvifColorPictures
        .twelveBit(NCLX)
        .thumbnail()
        .size.width
    val drawn = decodedBy(decoder, overlay(FILL + ALPHA))
    withClue("the fill") { texel(drawn, side + side / 2, side / 2) shouldBe FILL + ALPHA }
    withClue("the input is opaque") { texel(drawn, side / 2, side / 2).last() shouldBe WIDE }
  }

  @Test
  fun `inputs not known to be eight bit are held to sixteen bit RGB`() {
    val size = Size(8, 8)
    val inputs = listOf(HeifOverlayInput(2, 0, 0, size))
    val opaque = HeifCanvasFill(0, 0, 0, WIDE)
    val clear = HeifCanvasFill(0, 0, 0, ALPHA)
    val filter = { fill: HeifCanvasFill, deep: Boolean ->
      overlayAssembly(HeifOverlay(inputs, Size(16, 8), fill), "null", color = null, deep).filter
    }
    filter(opaque, true) shouldContain "format=rgb48be"
    filter(clear, true) shouldContain "format=rgba64be"
    filter(opaque, false) shouldContain "format=rgb24"
    filter(clear, false) shouldContain "format=rgba"
  }

  @Test
  fun `a sixteen bit canvas holds each channel whole with its high byte first`() {
    val fill = HeifCanvasFill(0x7FFF, 0x8000, 0xC948, 0x1234)
    val texel = { format: String -> canvasTexels(fill, color = null, format).shouldNotBeNull().single().toList() }
    texel("rgb48be") shouldBe bytes(0x7F, 0xFF, 0x80, 0x00, 0xC9, 0x48)
    texel("rgba64be") shouldBe bytes(0x7F, 0xFF, 0x80, 0x00, 0xC9, 0x48, 0x12, 0x34)
  }

  private fun bytes(vararg values: Int): List<Byte> = values.map { it.toByte() }

  // One twelve-bit still at the left of a canvas twice its width, painted [fill].
  private fun overlay(fill: List<Int>): ByteArray {
    val input = AvifColorPictures.twelveBit(NCLX).thumbnail()
    val side = input.size.width
    return HeifOverlays.overlay("avif", input, listOf(0 to 0), Size(2 * side, side), fill, NCLX)
  }

  // The red, green, blue and alpha codes at [x] and [y] of [decoded], which must have come back at sixteen bits.
  private fun texel(
    decoded: DecodedPicture,
    x: Int,
    y: Int,
  ): List<Int> {
    val rgba =
      withClue("a twelve-bit picture decoded at eight bits") {
        decoded.samples.shouldBeInstanceOf<StoredSamples.Rgba16>()
      }.rgba
    val at = (y * decoded.size.width + x) * RGBA
    return (0 until RGBA).map { rgba[at + it].toInt() and WIDE }
  }

  private companion object {
    val decoder = FfmpegPictureDecoder(hostFfmpeg)

    // BT.709 primaries and matrix with the sRGB transfer at limited range, so the fill's codes are its own.
    val NCLX = CicpTag(1, 13, 1, false)

    // A fill no channel of which is an eight-bit code widened, so a canvas painted at eight bits reads off it.
    val FILL = listOf(0x1234, 0x8081, 0xC0DE)
    const val ALPHA = 0x8000
    const val WIDE = 65535
    const val WIDE_PER_BYTE = 257
    const val TWELVE_BITS = 12
    const val RGB = 3
    const val RGBA = 4

    // ffmpeg's swscale limit: a YCbCr source past eight bits lands in sixteen-bit RGB short of full scale, up to four
    // ten-bit codes, on top of PICTURE_DRIFT eight-bit codes of its integer conversion.
    const val WIDE_SHORTFALL = 4 * 64 + PICTURE_DRIFT * WIDE_PER_BYTE
  }
}
