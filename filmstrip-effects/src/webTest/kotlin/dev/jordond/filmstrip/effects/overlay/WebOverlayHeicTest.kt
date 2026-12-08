package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.HeicEncodedPictures
import dev.jordond.filmstrip.test.HeicEncodedPictures.Encoded
import dev.jordond.filmstrip.test.HeifOverlays
import dev.jordond.filmstrip.test.HeifStills
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test

class WebOverlayHeicTest {
  @Test
  fun aDecoderThatCannotReadHevcRefusesByName() =
    runTest {
      val probe = hevcConfigSupported
      hevcConfigSupported = { _, _ -> false }
      try {
        refusedBy(HeicEncodedPictures.RED.bytes()) shouldBe BROWSER_HEVC_DECODER_MISSING
      } finally {
        hevcConfigSupported = probe
      }
    }

  @Test
  fun aFrameThatDoesNotFitBesideTheCanvasRefusesBeforeAnyDecoderExists() =
    runTest {
      val probe = hevcConfigSupported
      var asked = false
      hevcConfigSupported = { _, _ -> true.also { asked = true } }
      try {
        val item = HeicEncodedPictures.RED.thumbnail()
        val bytes =
          HeifStills.still(
            "heic",
            item.itemType,
            item.configuration,
            item.codestream,
            Size(12000, 12000),
            NCLX,
          )

        refusedBy(bytes).contains("too large") shouldBe true
        asked shouldBe false
      } finally {
        hevcConfigSupported = probe
      }
    }

  @Test
  fun aSingleHeicDrawsItsFourQuadrants() =
    runTest {
      val picture = decoded(HeicEncodedPictures.QUADRANTS.bytes()) ?: return@runTest

      picture.size shouldBe Size(128, 128)
      picture.limits shouldBe emptyList()
      quadrantsOf(picture, HeicEncodedPictures.QUADRANTS)
    }

  @Test
  fun aFullRangeHeicDrawsTheSameColourAsALimitedOne() =
    runTest {
      val full = decoded(HeicEncodedPictures.RED_FULL_RANGE.bytes()) ?: return@runTest
      val limited = decoded(HeicEncodedPictures.RED.bytes()) ?: return@runTest

      withClue("full read ${full.at(32, 32)}") {
        near(full.at(32, 32), HeicEncodedPictures.RED.colours.single()) shouldBe
          true
      }
      near(limited.at(32, 32), HeicEncodedPictures.RED.colours.single()) shouldBe true
    }

  @Test
  fun aGridPutsEveryTileInItsCell() =
    runTest {
      val tiles =
        listOf(HeicEncodedPictures.RED, HeicEncodedPictures.GREEN, HeicEncodedPictures.BLUE, HeicEncodedPictures.YELLOW)
      val first = tiles.first().thumbnail()
      val bytes =
        HeifStills.grid(
          "heic",
          first.itemType,
          first.configuration,
          first.codestream,
          Size(64, 64),
          nclx = NCLX,
          images = tiles.map { it.thumbnail() },
        )
      val picture = decoded(bytes) ?: return@runTest

      picture.size shouldBe Size(128, 128)
      tiles.forEachIndexed { index, tile ->
        withClue("tile $index") {
          near(picture.at(32 + 64 * (index % 2), 32 + 64 * (index / 2)), tile.colours.single()) shouldBe
            true
        }
      }
    }

  @Test
  fun anOverlayPlacesItsInputsByPositionAndShowsItsFill() =
    runTest {
      val red = HeicEncodedPictures.RED
      val blue = HeicEncodedPictures.BLUE
      val fill = listOf(0, 65535, 0, 65535)
      val bytes =
        HeifOverlays.overlay(
          "heic",
          red.thumbnail(),
          listOf(0 to 0, 80 to 0),
          Size(160, 64),
          fill,
          NCLX,
          images = listOf(red.thumbnail(), blue.thumbnail()),
        )
      val picture = decoded(bytes) ?: return@runTest

      picture.size shouldBe Size(160, 64)
      withClue("first") { near(picture.at(32, 32), red.colours.single()) shouldBe true }
      withClue("second") { near(picture.at(112, 32), blue.colours.single()) shouldBe true }
      withClue("fill") { near(picture.at(72, 32), listOf(0, 255, 0)) shouldBe true }
    }

  @Test
  fun aTurnedHeicDrawsUpright() =
    runTest {
      val red = HeicEncodedPictures.RED
      val blue = HeicEncodedPictures.BLUE
      val side =
        HeifOverlays.overlay(
          "heic",
          red.thumbnail(),
          listOf(0 to 0, 64 to 0),
          Size(128, 64),
          nclx = NCLX,
          images = listOf(red.thumbnail(), blue.thumbnail()),
        )
      val picture = decoded(OrientedPictures.taggedHeif(side, 1, null)) ?: return@runTest

      picture.shownSize shouldBe Size(64, 128)
      withClue("top") { near(picture.at(32, 32), blue.colours.single()) shouldBe true }
      withClue("bottom") { near(picture.at(32, 96), red.colours.single()) shouldBe true }
    }

  @Test
  fun aHeicWithAlphaDrawsItsAlphaPlane() =
    runTest {
      val picture = decoded(HeicEncodedPictures.WITH_ALPHA.bytes()) ?: return@runTest

      quadrantsOf(picture, HeicEncodedPictures.WITH_ALPHA)
      withClue("top alpha") {
        (abs(picture.alphaAt(32, 32) - HeicEncodedPictures.ALPHA_TOP) <= ALPHA_TOLERANCE) shouldBe
          true
      }
      withClue("bottom alpha") {
        (abs(picture.alphaAt(32, 96) - HeicEncodedPictures.ALPHA_BOTTOM) <= ALPHA_TOLERANCE) shouldBe
          true
      }
    }

  @Test
  fun aTenBitHeicIsDrawnAtEightBitsThroughTheBrowsersConversionAndSaysSo() =
    runTest {
      val picture = decoded(HeicEncodedPictures.TEN_BIT.bytes()) ?: return@runTest

      picture.limits.map { it.reason } shouldBe
        listOf(DegradationReason.PrecisionReduced, DegradationReason.ColorSpaceConverted)
      val drawn = picture.at(32, 32)
      near(drawn, HeicEncodedPictures.TEN_BIT.colours.single(), BROWSER_HEVC_OPAQUE_TOLERANCE) shouldBe true
    }

  private fun quadrantsOf(
    picture: OverlayPicture,
    still: Encoded,
  ) {
    still.colours.forEachIndexed { index, colour ->
      val at = picture.at(32 + 64 * (index % 2), 32 + 64 * (index / 2))
      withClue("quadrant $index read $at") { near(at, colour) shouldBe true }
    }
  }

  private suspend fun refusedBy(bytes: ByteArray): String {
    val source = ImageSource.ofBytes(bytes)
    val images = OverlayImages()
    images.preload(source)
    return images[source].shouldBeInstanceOf<OverlayDecode.Refused>().message
  }

  private suspend fun decoded(bytes: ByteArray): OverlayPicture? {
    val source = ImageSource.ofBytes(bytes)
    val images = OverlayImages()
    images.preload(source)
    return when (val decode = images[source]) {
      is OverlayDecode.Decoded -> {
        decode.picture
      }
      is OverlayDecode.Refused -> {
        withClue("refusal") { decode.message shouldBe BROWSER_HEVC_DECODER_MISSING }
        println("no HEVC decoder in this browser, decode cases skipped")
        null
      }
      else -> {
        error("a HEIC is drawn or refused by name, not $decode")
      }
    }
  }

  private fun OverlayPicture.at(
    x: Int,
    y: Int,
  ): List<Int> {
    val samples = source.shouldBeInstanceOf<OverlaySource.Samples>().samples
    return List(RGB) { (samples[(y * shownSize.width + x) * TEXELS + it].toInt() and TOP) / EIGHT_BIT_STEP }
  }

  private fun OverlayPicture.alphaAt(
    x: Int,
    y: Int,
  ): Int =
    (
      source.shouldBeInstanceOf<OverlaySource.Samples>().samples[(y * shownSize.width + x) * TEXELS + RGB].toInt() and
        TOP
    ) /
      EIGHT_BIT_STEP

  private fun near(
    read: List<Int>,
    expected: List<Int>,
    tolerance: Int = ENCODED_TOLERANCE,
  ): Boolean = read.zip(expected).all { (a, b) -> abs(a - b) <= tolerance }

  private companion object {
    val NCLX = CicpTag(1, 13, 1, false)
    const val RGB = 3
    const val TEXELS = 4
    const val TOP = 0xFFFF
    const val ENCODED_TOLERANCE = 6
    const val ALPHA_TOLERANCE = 4
    const val BROWSER_HEVC_OPAQUE_TOLERANCE = 8
  }
}
