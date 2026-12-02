@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifWithoutOrientation
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.unsafeCast
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class WebOverlayClapTest {
  @Test
  fun aCentredAnOffsetAndACornerClapDrawTheTexelsCoreCropsTo() =
    runTest {
      val crops =
        listOf(
          "centred" to PictureCrop(6, 10, Size(20, 12)),
          "offset" to PictureCrop(1, 14, Size(20, 12)),
          "corner" to PictureCrop(0, 0, Size(20, 12)),
        )
      for ((name, nclx) in ROUTES) {
        val still = MatrixAvif.EIGHT_BIT_444.bytes(nclx)
        val full = drawnTexels(resolvedOverlay(still))
        for ((clap, expected) in crops) {
          val clapped = OrientedPictures.heifWithProperties(still, listOf(CLAPS.getValue(clap)))
          withClue("$name $clap crop") { pictureCropOf(clapped) shouldBe expected }

          val overlay = resolvedOverlay(clapped)

          withClue("$name $clap route") {
            overlay.source::class shouldBe
              if (name == "evaluated") OverlaySource.Samples::class else OverlaySource.Codes::class
          }
          withClue("$name $clap size") { overlay.size shouldBe expected.size }
          assertTexels(full.cropped(expected), drawnTexels(overlay), "$name $clap texels")
        }
      }
    }

  @Test
  fun aClapAheadOfATurnIsCutBeforeTheTurn() =
    runTest {
      val still = MatrixAvif.EIGHT_BIT_444.bytes(ROUTES.first().second)
      val full = drawnTexels(resolvedOverlay(still))
      val clapped = OrientedPictures.heifWithProperties(still, listOf(CLAPS.getValue("offset"), QUARTER_TURN))
      val crop = pictureCropOf(clapped).shouldNotBeNull()

      val overlay = resolvedOverlay(clapped)

      overlay.orientation shouldBe pictureOrientationOf(clapped)
      overlay.size shouldBe crop.size
      assertTexels(full.cropped(crop), drawnTexels(overlay))
    }

  @Test
  fun aClapAfterATurnIsCutAtTheStoredRectangleCoreReads() =
    runTest {
      val still = MatrixAvif.EIGHT_BIT_444.bytes(ROUTES.first().second)
      val full = drawnTexels(resolvedOverlay(still))
      val clapped = OrientedPictures.heifWithProperties(still, listOf(QUARTER_TURN, CLAPS.getValue("offset")))
      val crop = pictureCropOf(clapped).shouldNotBeNull()

      val overlay = resolvedOverlay(clapped)

      overlay.orientation shouldBe pictureOrientationOf(clapped)
      overlay.size shouldBe crop.size
      assertTexels(full.cropped(crop), drawnTexels(overlay))
    }

  @Test
  fun theBrowserDecodesTheDroppedBytesUncropped() =
    runTest {
      val still = MatrixAvif.EIGHT_BIT_444.bytes(ROUTES.first().second)
      val stored = resolvedOverlay(still).size
      for (clap in CLAPS.values) {
        val clapped = OrientedPictures.heifWithProperties(still, listOf(clap))
        val handed = heifWithoutOrientation(clapped).shouldBeInstanceOf<UnturnedHeif.Dropped>().bytes

        val bitmap = bitmapOf(handed)

        Size(bitmap.width, bitmap.height) shouldBe stored
      }
    }

  private fun drawnTexels(overlay: WebGlOverlay): Texels =
    when (val source = overlay.source) {
      is OverlaySource.Samples -> {
        Texels(overlay.size, IntArray(source.samples.size) { source.samples[it].toInt() })
      }
      is OverlaySource.Image -> {
        val codes = codesOf(source.image.unsafeCast<ImageBitmap>()).shouldNotBeNull()
        Texels(overlay.size, IntArray(codes.size) { codes[it].toInt() and BYTE })
      }
      is OverlaySource.Codes -> {
        Texels(overlay.size, IntArray(source.codes.size) { source.codes[it].toInt() and BYTE })
      }
    }

  private suspend fun resolvedOverlay(bytes: ByteArray): WebGlOverlay {
    val image = ImageOverlay(ImageSource.ofBytes(bytes), Corner.TopEnd)
    val resolver = BuiltInEffectResolver()
    resolver.prepare(Composition(listOf(Track(listOf(Clip(MediaSource.ofUri(CLIP), effects = listOf(image)))))))
    val resolution = resolver.resolve(image, CAPABILITIES, ATTRIBUTES).shouldBeInstanceOf<EffectResolution.Resolved>()
    return resolution.effect.overlay.shouldNotBeNull()
  }

  private class Texels(
    val size: Size,
    val channels: IntArray,
  ) {
    fun cropped(crop: PictureCrop): Texels {
      val width = crop.size.width
      val kept =
        IntArray(width * crop.size.height * CHANNELS) {
          val texel = it / CHANNELS
          val row = crop.top + texel / width
          val column = crop.left + texel % width
          channels[(row * size.width + column) * CHANNELS + it % CHANNELS]
        }
      return Texels(crop.size, kept)
    }
  }

  private fun assertTexels(
    expected: Texels,
    actual: Texels,
    message: String? = null,
  ) {
    withClue(message) {
      actual.size shouldBe expected.size
      actual.channels shouldBe expected.channels
    }
  }

  private companion object {
    const val BYTE = 0xFF
    const val CHANNELS = 4
    const val CLIP = "blob:clip"

    val ROUTES = listOf("decoded" to CicpTag(1, 13, 1, true), "evaluated" to CicpTag(9, 13, 10, true))

    val CLAPS =
      mapOf(
        "centred" to OrientedPictures.cleanAperture(20, 12),
        "offset" to
          OrientedPictures.cleanAperture(20, 12, horizontalOffset = -9, verticalOffset = 7, offsetDenominator = 2),
        "corner" to OrientedPictures.cleanAperture(20, 12, horizontalOffset = -6, verticalOffset = -10),
      )
    val QUARTER_TURN = OrientedPictures.quarterTurn(1)

    val FRAME = Size(1280, 720)
    val CAPABILITIES =
      RenderCapabilities(
        api = RenderApi.WebGl,
        supportsFragmentShader = true,
        supportsComputeShader = false,
        supportsHdr = false,
        colorSpaces = setOf(ColorSpace.Bt709),
        maxTextureSize = 4_096,
        features = emptySet(),
      )
    val ATTRIBUTES =
      Attributes(
        inputSize = FRAME,
        outputSize = FRAME,
        layoutSize = FRAME,
        colorSpace = ColorSpace.Bt709,
        hdrTransfer = null,
        frameRate = FrameRate.of(30),
        span = TimeRange.of(Duration.ZERO, 10.seconds),
        opaque = NormalizedRect.Full,
        previewClock = null,
        storedSize = FRAME,
      )
  }
}
