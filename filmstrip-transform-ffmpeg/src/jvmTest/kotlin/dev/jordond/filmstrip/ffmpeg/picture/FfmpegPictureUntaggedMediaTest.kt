package dev.jordond.filmstrip.ffmpeg.picture

import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.effects.overlay.StoredSamples
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.HdrRender
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.HeifStills
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FfmpegPictureUntaggedMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a gAMA sRGB PNG lands untagged whatever its decode carries`() {
    if (!fixture.available()) return
    val png = ColorPictures.GAMMA_SRGB.pngOf(OVERLAY_SIZE)
    withClue("core reads the gAMA sRGB PNG as tagged") { pictureColor(png).shouldBeNull() }
    val spec = ImageOverlay(ImageSource.ofBytes(png), Corner.TopStart)

    withClue("the SDR graph does not open the PNG as it is") {
      resolvedImage(spec, SDR) shouldBeSameInstanceAs spec.image
    }
    assertLandsUntagged("gAMA sRGB", spec, decoded(png))
  }

  @Test
  fun `an AVIF whose only color is its codestream's lands untagged whatever its decode carries`() {
    if (!fixture.available()) return
    val avif = p3CodestreamAvif()
    withClue("core reads the codestream's color as the AVIF's own") { pictureColor(avif).shouldBeNull() }
    val spec = ImageOverlay(ImageSource.ofBytes(avif), Corner.TopStart)
    val decoded = decoded(avif)
    val stored = decoded.samples.shouldBeInstanceOf<StoredSamples.Argb>().argb

    val drawn =
      withClue("the AVIF reached the SDR graph undecoded") {
        resolvedImage(spec, SDR).shouldBeInstanceOf<ImageSource.Bytes>()
      }
    withClue("the PNG handed to the graph describes its color") { pictureColor(drawn.toByteArray()).shouldBeNull() }
    val image = ImageIO.read(ByteArrayInputStream(drawn.toByteArray()))
    withClue("SDR codes") { image.getRGB(0, 0, image.width, image.height, null, 0, image.width) shouldBe stored }
    assertLandsUntagged("P3 codestream AVIF", spec, decoded)
  }

  private fun assertLandsUntagged(
    name: String,
    spec: ImageOverlay,
    decoded: DecodedPicture,
  ) {
    val argb = decoded.samples.shouldBeInstanceOf<StoredSamples.Argb>().argb
    val texel = intArrayOf(argb[decoded.size.height / 2 * decoded.size.width + decoded.size.width / 2])
    decoded.color?.let { carried ->
      withClue("$name's decode moves nothing") {
        pictureLight(carried, texel).contentEquals(pictureLight(null, texel)).shouldBeFalse()
      }
    }
    for (transfer in HdrTransfer.entries) {
      val mapped =
        resolvedImage(
          spec,
          HdrRender.attributes(transfer, 2.seconds),
        ).shouldBeInstanceOf<ImageSource.Bytes>().toByteArray()
      val graded = ImageIO.read(ByteArrayInputStream(mapped))
      val signal = transfer.signalFromNits(pictureLight(null, texel).copyOf(3))
      val expected = signal.map { (it.coerceIn(0f, 1f) * SIXTEEN_BIT_MAX).roundToInt() }
      val landed =
        graded.raster
          .getPixel(graded.width / 2, graded.height / 2, IntArray(4))
          .copyOf(3)
          .toList()
      withClue("$transfer $name") { landed shouldBe expected }
    }
  }

  private fun decoded(bytes: ByteArray): DecodedPicture {
    val read = decoder.decode(ImageSource.ofBytes(bytes))
    return withClue("this ffmpeg decoded nothing: $read") {
      (read as? OverlayPictureRead.Read)?.value.shouldNotBeNull()
    }
  }

  private fun resolvedImage(
    spec: ImageOverlay,
    attributes: Attributes,
  ): ImageSource {
    val resolution = BuiltInEffectResolver(decoder).resolve(spec, CAPABILITIES, attributes)
    return resolution
      .shouldBeInstanceOf<EffectResolution.Resolved>()
      .effect.fragment.auxInputs
      .first()
      .image
  }

  private fun p3CodestreamAvif(): ByteArray =
    HeifStills.still(
      brand = "avif",
      itemType = "av01",
      configuration = AV1_CONFIGURATION_BOX.hex(),
      codestream = P3_CODESTREAM.hex(),
      size = Size(8, 8),
    )

  private fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

  private companion object {
    val decoder = FfmpegPictureDecoder(hostFfmpeg)
    val FRAME = Size(640, 360)
    val SDR =
      Attributes(
        inputSize = FRAME,
        outputSize = FRAME,
        layoutSize = FRAME,
        colorSpace = ColorSpace.Bt709,
        hdrTransfer = null,
        frameRate = FrameRate.of(30),
        span = TimeRange.of(Duration.ZERO, 2.seconds),
        opaque = NormalizedRect.Full,
        previewClock = null,
        storedSize = FRAME,
      )

    const val P3_CODESTREAM = "0a081808bf6c86068342320c10000002dd90816283ea9354"

    const val AV1_CONFIGURATION_BOX = "0000000c" + "61763143" + "81000c00"
  }
}
