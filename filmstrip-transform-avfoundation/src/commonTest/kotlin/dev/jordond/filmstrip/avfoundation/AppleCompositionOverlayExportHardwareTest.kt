package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.test.Test

/**
 * Overlays declared on the composition: drawn over a bar, blended at their own opacity, and drawn over the
 * gap before a late primary.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleCompositionOverlayExportHardwareTest : AppleOverlayExportCase() {
  // A composition overlay is placed on the output frame, so one authored into a bar draws there and
  // the fill keeps its own color everywhere else.
  @Test
  fun `draws a composition overlay over a solid bar`() =
    runTest(timeout = TIMEOUT) {
      val portrait = fixture(PORTRAIT)
      val badge = ImageOverlay(ImageSource.ofBytes(RED_PNG), Corner.TopStart)

      val box = letterboxed(portrait, "bar-overlay", overlay = badge)
      val rect = badge.placedOn(box.size, RASTER).rectOn(box.size)
      withClue("the badge reaches ${rect.right}, past the bar at ${box.bar}") { (rect.right < box.bar).shouldBeTrue() }

      val drawn = frameOf(box.path, MIDDLE)
      assertClose(drawn.average(rect.middleX, rect.middleY), RED, "the badge in the bar")
      assertClose(drawn.average(rect.middleX, (rect.bottom + 1f) / 2f), tealDrawn, "the bar under the badge")
      assertClose(drawn.average(1f - box.bar / 2f, 0.5f), tealDrawn, "the far bar")
      remove(box.path)
    }

  // An SDR overlay blends on the buffer's own codes on every backend, and both colors land there as
  // authored, so where a partial opacity lands is predicted from the two colors' own codes. Red's
  // green and blue sit at zero, where sRGB's curve and BT.709's part company, so the case also says
  // which of the two the blend ran on.
  @Test
  fun `blends a half opaque composition overlay with the bar under it`() =
    runTest(timeout = TIMEOUT) {
      val portrait = fixture(PORTRAIT)
      assertBlendsWithTheBar(portrait, HALF, "bar-overlay-half")
    }

  @Test
  fun `blends a quarter opaque composition overlay with the bar under it`() =
    runTest(timeout = TIMEOUT) {
      val portrait = fixture(PORTRAIT)
      assertBlendsWithTheBar(portrait, QUARTER, "bar-overlay-quarter")
    }

  @Test
  fun `draws a composition overlay over the gap before a late primary`() =
    runTest(timeout = TIMEOUT) {
      assertDrawsOverTheGap(cropped = true, "gap-overlay")
    }

  // No geometry effect runs here, so nothing but the fill stands in for the picture the gap lacks.
  @Test
  fun `draws a composition overlay over the gap before a late primary with no geometry effect`() =
    runTest(timeout = TIMEOUT) {
      assertDrawsOverTheGap(cropped = false, "gap-overlay-uncropped")
    }

  private suspend fun assertDrawsOverTheGap(
    cropped: Boolean,
    name: String,
  ) {
    val portrait = fixture(PORTRAIT)
    val badge = ImageOverlay(ImageSource.ofBytes(RED_PNG), Corner.TopStart)

    val box = letterboxed(portrait, name, overlay = badge, start = GAP, cropped = cropped)
    val rect = badge.placedOn(box.size, RASTER).rectOn(box.size)

    val drawn = frameOf(box.path, GAP / 2)
    assertClose(drawn.average(rect.middleX, rect.middleY), RED, "the badge over the gap")
    assertClose(drawn.average(0.5f, 0.5f), tealDrawn, "the gap where the picture will be")
    remove(box.path)
  }

  private suspend fun assertBlendsWithTheBar(
    portrait: String,
    opacity: Float,
    name: String,
  ) {
    val badge = ImageOverlay(ImageSource.ofBytes(RED_PNG), Corner.TopStart, opacity = opacity)
    val box = letterboxed(portrait, name, overlay = badge)
    val rect = badge.placedOn(box.size, RASTER).rectOn(box.size)

    val inCodes = TEAL.asBufferCodes().towards(RED.asBufferCodes(), badge.opacity).inProbeCodes()
    val inSrgb = TEAL.towards(RED, badge.opacity)
    val gap = distance(inCodes, inSrgb)
    val drawn = frameOf(box.path, MIDDLE).average(rect.middleX, rect.middleY)
    remove(box.path)

    withClue("at $opacity the buffer's codes and sRGB's both ask for $inCodes, so nothing tells them apart") {
      (gap > 0).shouldBeTrue()
    }
    withClue("the badge at $opacity drew $drawn, where the buffer's codes ask for $inCodes and sRGB's for $inSrgb") {
      (distance(drawn, inCodes) * 2 < gap).shouldBeTrue()
    }
  }

  private val NormalizedRect.middleX: Float get() = (left + right) / 2f

  /**
   * The color a source over draw of [overlay] at [opacity] leaves on this one, worked on sRGB's code
   * values in `0..255` rather than on the buffer's own.
   */
  private fun Triple<Int, Int, Int>.towards(
    overlay: Triple<Int, Int, Int>,
    opacity: Float,
  ): Triple<Int, Int, Int> {
    fun channel(
      under: Int,
      over: Int,
    ): Int = (under + (over - under) * opacity).roundToInt()
    return Triple(channel(first, overlay.first), channel(second, overlay.second), channel(third, overlay.third))
  }

  /**
   * The buffer codes a source over draw of [overlay] at [opacity] leaves on these, channel by channel.
   */
  private fun FloatArray.towards(
    overlay: FloatArray,
    opacity: Float,
  ): FloatArray = FloatArray(size) { this[it] + (overlay[it] - this[it]) * opacity }
}
