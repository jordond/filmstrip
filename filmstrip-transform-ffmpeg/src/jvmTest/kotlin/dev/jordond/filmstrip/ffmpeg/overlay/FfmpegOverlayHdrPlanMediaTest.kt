package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.slideIn
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.FIXTURE_SIZE
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.drawnRect
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREEN
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREY
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What an overlay on a kept grade plans: which blends resolve exactly, the rectangle the blend runs
 * on, and how often a still decodes to light.
 */
class FfmpegOverlayHdrPlanMediaTest : FfmpegOverlayHdrCase() {
  @Test
  fun `the pre-map carries each texel onto the grade's signal and its alpha across untouched`() {
    val texels = intArrayOf(WHITE, MID_GREY, MID_GREEN, MID_GREEN and TRANSLUCENT_MASK or HALF_ALPHA)
    val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, 2, 2, texels, 0, 2) }
    val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

    for (transfer in HdrTransfer.entries) {
      val resolution = resolve(ImageOverlay(ImageSource.ofBytes(png), Corner.TopStart), transfer)
      val resolved =
        withClue("a translucent texel blends in linear light") {
          resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
        }
      val images =
        resolved.effect.fragment.auxInputs
          .map { it.image.shouldBeInstanceOf<ImageSource.Bytes>().bytes }
      withClue("the picture is read once for its color and once for its alpha") { images.size shouldBe 2 }
      images[1] shouldBe images[0]
      val raster = ImageIO.read(ByteArrayInputStream(images[0])).raster

      texels.forEachIndexed { index, texel ->
        val signal = transfer.signalFromNits(authoredHdrNits(texel))
        val alpha = alphaOf(texel) * SIXTEEN_BIT_MAX / 255
        val expected = IntArray(3) { (signal[it] * SIXTEEN_BIT_MAX).roundToInt() } + alpha
        withClue("$transfer texel $index") { raster.getPixel(index % 2, index / 2, IntArray(4)) shouldBe expected }
      }
    }
  }

  @Test
  fun `an opaque still overlay on a kept grade resolves exactly`() {
    val png = pngOf(WHITE, OVERLAY_SIZE)
    val resolution = resolve(ImageOverlay(ImageSource.ofBytes(png), Corner.TopStart), HdrTransfer.Pq)

    withClue("every texel it draws is opaque, so it lands on the rule") {
      resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    }
  }

  @Test
  fun `an opaque overlay sliding on a kept grade resolves exactly`() {
    val sliding = overlay(WHITE, animation = slideIn(OverlayOffset(SLIDE_FRACTION, 0f), RAMP))

    for (transfer in HdrTransfer.entries) {
      withClue("$transfer: a slide keeps every texel opaque") {
        resolve(sliding, transfer).shouldBeInstanceOf<EffectResolution.Resolved>()
      }
    }
  }

  @Test
  fun `a fading or translucent overlay on a kept grade resolves exactly`() {
    for (transfer in HdrTransfer.entries) {
      for (spec in listOf(overlay(WHITE, animation = fade(inDuration = RAMP)), overlay(WHITE, HALF))) {
        withClue("$transfer: partial alpha blends in linear light") {
          resolve(spec, transfer).shouldBeInstanceOf<EffectResolution.Resolved>()
        }
      }
    }
  }

  // The blend runs on the part of the frame the overlay covers, cut on even pixels, rather than on the whole frame. The
  // cut holds the rectangle the shared placement draws and is at most one pixel wider on each side.
  @Test
  fun `the blend on a kept grade runs on the overlay's rectangle rather than the frame`() {
    val spec = overlay(WHITE)
    val resolved = resolve(spec, HdrTransfer.Pq).shouldBeInstanceOf<EffectResolution.Resolved>()
    val crop =
      withClue("a graded overlay names the region it blends on") {
        resolved.effect.fragment.crop
          .shouldNotBeNull()
      }
    val cut = "${crop.width}x${crop.height} at ${crop.x}, ${crop.y}"
    val (x, y) = listOf(crop.x, crop.y).map { it.shouldNotBeNull().toInt() }
    val (width, height) = listOf(crop.width, crop.height).map { it.toInt() }
    val rect = drawnRect(spec, FIXTURE_SIZE, TimeRange.of(Duration.ZERO, 2.seconds), Duration.ZERO)
    val left = rect.left * FIXTURE_SIZE.width
    val top = rect.top * FIXTURE_SIZE.height
    val right = rect.right * FIXTURE_SIZE.width
    val bottom = rect.bottom * FIXTURE_SIZE.height
    val what = "the cut $cut around $left, $top to $right, $bottom"

    withClue("$what is not exact") { crop.exact.shouldBeTrue() }
    withClue("$what is off the chroma grid") { (x % 2 == 0 && y % 2 == 0).shouldBeTrue() }
    withClue("$what misses it") {
      (x <= left + 1 && y <= top + 1 && x + width >= right - 1 && y + height >= bottom - 1).shouldBeTrue()
    }
    withClue("$what is loose") {
      (x >= left - 2 && y >= top - 2 && x + width <= right + 2 && y + height <= bottom + 2).shouldBeTrue()
    }
    withClue("$what is not smaller than the frame") {
      (width * height * 4 < FIXTURE_SIZE.width * FIXTURE_SIZE.height).shouldBeTrue()
    }
  }

  // A branch read with no timeline is one frame, so its decode runs once rather than on every frame of the region.
  @Test
  fun `a still overlay on a kept grade decodes its picture to light once`() {
    for (transfer in HdrTransfer.entries) {
      val still = resolve(overlay(WHITE, HALF), transfer).shouldBeInstanceOf<EffectResolution.Resolved>()
      val fragment = still.effect.fragment
      val (picture, mask) = fragment.auxInputs
      withClue("$transfer: the picture is decoded on its branch") {
        picture.chain.last() shouldBe fragment.chain.dropLast(PREMULTIPLY_NODES).last()
      }
      withClue("$transfer: a still picture is looped, so its decode runs per frame") { picture.timeline.shouldBeNull() }
      withClue("$transfer: an ungated still alpha is looped") { mask.timeline.shouldBeNull() }

      val windowed =
        ImageOverlay(
          image = ImageSource.ofBytes(pngOf(WHITE, OVERLAY_SIZE)),
          corner = Corner.TopStart,
          opacity = HALF,
          visibleDuring = TimeRange.of(Duration.ZERO, 1.seconds),
        )
      val gated =
        resolve(windowed, transfer)
          .shouldBeInstanceOf<EffectResolution.Resolved>()
          .effect.fragment.auxInputs
      withClue("$transfer: a gated overlay's picture still holds one frame") { gated[0].timeline.shouldBeNull() }
      withClue("$transfer: the gate reads the clock, so the alpha runs every frame") {
        gated[1].timeline.shouldNotBeNull()
      }

      val sliding = overlay(WHITE, animation = slideIn(OverlayOffset(SLIDE_FRACTION, 0f), RAMP))
      val driven =
        resolve(sliding, transfer)
          .shouldBeInstanceOf<EffectResolution.Resolved>()
          .effect.fragment.auxInputs
      withClue("$transfer: the slide moves both windows, so both branches run every frame") {
        driven.all { it.timeline != null }.shouldBeTrue()
      }

      val fading =
        resolve(
          overlay(WHITE, animation = fade(inDuration = RAMP)),
          transfer,
        ).shouldBeInstanceOf<EffectResolution.Resolved>()
      val (held, faded) = fading.effect.fragment.auxInputs
      withClue("$transfer: a fade leaves the picture where it is, so it holds one frame") {
        held.timeline.shouldBeNull()
      }
      // HLG's decode to light is a geq of its own that keeps the alpha it reads, so the fade is the geq that writes
      // another.
      val fades = { chain: List<FilterNode> ->
        chain.any { node ->
          node.name == "geq" &&
            node.arguments.any { it.key == "a" && it.value != "alpha(X,Y)" }
        }
      }
      withClue("$transfer: a faded picture fades its color") { fades(held.chain).shouldBeFalse() }
      withClue("$transfer: the fade drives the alpha on every frame") { faded.timeline.shouldNotBeNull() }
      withClue("$transfer: the fade is not on the alpha's branch") { fades(faded.chain).shouldBeTrue() }
    }
  }

  private fun alphaOf(argb: Int): Int = argb ushr 24

  private companion object {
    // The geq that premultiplies the region's light by its alpha, which its chain ends on after the decode to light.
    const val PREMULTIPLY_NODES = 1

    const val HALF = 0.5f

    // A texel at half alpha, built from an opaque color by swapping its alpha byte.
    const val TRANSLUCENT_MASK = 0x00FFFFFF
    const val HALF_ALPHA = 0x80 shl 24
  }
}
