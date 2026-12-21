package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.ycbcrCodes
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.RampFixture
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegLayerMediaTest {
  private val frames = FilterFrames()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))
  private val rows = MediaSource.ofPath(RampFixture.Rows.write(FRAME, RATE).absolutePath)
  private val columns = MediaSource.ofPath(RampFixture.Columns.write(FRAME, RATE).absolutePath)
  private val tall = MediaSource.ofPath(RampFixture.Columns.write(TALL, RATE).absolutePath)
  private val panel = MediaSource.Solid(PANEL, 1.seconds)

  private suspend fun at(
    composition: Composition,
    slot: Int,
  ): Yuv420Frame = frames.planesAt(composition, slot, spec)

  private fun layered(
    placement: LayerPlacement,
    source: MediaSource = panel,
    start: Duration = Duration.ZERO,
    under: MediaSource = rows,
  ): Composition =
    compositionOf {
      clip(under)
      track {
        start(start)
        placement(placement)
        clip(source)
      }
    }

  private fun lumaOf(colour: ArgbColor): Int =
    ycbcrReading(BT709, BT709, BT709).ycbcrCodes(
      colour.red * WIDE_STEP,
      colour.green * WIDE_STEP,
      colour.blue * WIDE_STEP,
      bitDepth = 8,
      fullRange = false,
    )[0]

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), FRAME).inWholePixelsOf(FRAME)

  private fun Yuv420Frame.assertEdges(
    rect: PixelRect,
    primary: Yuv420Frame,
    inside: Int,
    clue: String,
  ) {
    val middleX = (rect.left + rect.right) / 2
    val middleY = (rect.top + rect.bottom) / 2
    val drawn = listOf(rect.left to middleY, rect.right - 1 to middleY, middleX to rect.top, middleX to rect.bottom - 1)
    val beside =
      listOf(rect.left - 1 to middleY, rect.right to middleY, middleX to rect.top - 1, middleX to rect.bottom)
    withClue("$clue inside each edge") { drawn.map { (x, y) -> luma(x, y) } shouldBe List(4) { inside } }
    withClue("$clue outside each edge") {
      beside.map { (x, y) -> luma(x, y) } shouldBe beside.map { (x, y) -> primary.luma(x, y) }
    }
    beside.forEach { (x, y) -> abs(primary.luma(x, y) - inside) shouldBeGreaterThan MIN_CONTRAST }
  }

  private fun Yuv420Frame.lumaIn(rect: PixelRect): List<Int> =
    (rect.top until rect.bottom step PROBE_STEP).flatMap { y ->
      (rect.left until rect.right step PROBE_STEP).map { x -> luma(x, y) }
    }

  @Test
  fun `a layer's edges land on the shared whole pixels at an even and an odd offset`() =
    runTest(timeout = TIMEOUT) {
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT)
      val inside = lumaOf(PANEL)
      listOf(EVEN to "even", ODD to "odd").forEach { (rect, parity) ->
        val pixels = pixelsOf(rect)
        withClue("the $parity rect's origin") { (pixels.left % 2 == 1) shouldBe (parity == "odd") }
        at(layered(LayerPlacement(rect)), MIDDLE_SLOT).assertEdges(pixels, primary, inside, "the $parity rect")
      }
    }

  @Test
  fun `a translucent layer mixes the shared code at a half and a third`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT).lumaIn(pixels)
      val opaque = at(layered(LayerPlacement(WIDE), columns), MIDDLE_SLOT).lumaIn(pixels)
      opaque shouldNotBe primary
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val mixed = at(layered(LayerPlacement(WIDE, opacity), columns), MIDDLE_SLOT).lumaIn(pixels)
        val weight = layerWeightOf(opacity)
        withClue("opacity $opacity") {
          mixed shouldBe primary.indices.map { dissolvedCode(primary[it], opaque[it], weight) }
        }
      }
    }

  @Test
  fun `bars inside the rect read the primary and a cropping clip stops at the rect`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT)
      val contained = at(layered(LayerPlacement(WIDE), tall), MIDDLE_SLOT)
      val y = (pixels.top + pixels.bottom) / 2
      withClue(
        "the bar at the rect's left edge",
      ) { contained.luma(pixels.left, y) shouldBe primary.luma(pixels.left, y) }
      contained.luma((pixels.left + pixels.right) / 2, y) shouldNotBe primary.luma((pixels.left + pixels.right) / 2, y)

      val cropping =
        compositionOf {
          clip(rows)
          track {
            placement(WIDE)
            clip(tall) { effects { add(Scale(pixels.height, Fit.Crop)) } }
          }
        }
      val cropped = at(cropping, MIDDLE_SLOT)
      val x = (pixels.left + pixels.right) / 2
      withClue("the cropped clip covers the rect") {
        cropped.luma(x, pixels.top) shouldNotBe primary.luma(x, pixels.top)
        cropped.luma(x, pixels.bottom - 1) shouldNotBe primary.luma(x, pixels.bottom - 1)
      }
      withClue("and stops at it") {
        cropped.luma(x, pixels.top - 1) shouldBe primary.luma(x, pixels.top - 1)
        cropped.luma(x, pixels.bottom) shouldBe primary.luma(x, pixels.bottom)
      }
    }

  @Test
  fun `the slots before and after a layer equal the primary alone`() =
    runTest(timeout = TIMEOUT) {
      val composition =
        compositionOf {
          clip(rows)
          track {
            start(LAYER_START)
            placement(EVEN)
            solid(PANEL, 400.milliseconds)
          }
        }
      val alone = compositionOf { clip(rows) }
      listOf(BEFORE_SLOT, AFTER_SLOT).forEach { slot ->
        withClue("slot $slot") { at(composition, slot).lumaIn(FULL) shouldBe at(alone, slot).lumaIn(FULL) }
      }
      at(composition, INSIDE_SLOT).lumaIn(FULL) shouldNotBe at(alone, INSIDE_SLOT).lumaIn(FULL)
    }

  @Test
  fun `a layer outlasting the primary shows over its held last frame`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(EVEN)
      val last = at(compositionOf { clip(rows) }, LAST_PRIMARY_SLOT)
      val inside = lumaOf(PANEL)
      val outlasting =
        compositionOf {
          clip(rows)
          track {
            start(600.milliseconds)
            placement(EVEN)
            solid(PANEL, 1.seconds)
          }
        }

      at(outlasting, HELD_SLOT).assertEdges(pixels, last, inside, "a held slot")
    }

  @Test
  fun `two layers overlap in list order`() =
    runTest(timeout = TIMEOUT) {
      val composition =
        compositionOf {
          clip(rows)
          track {
            placement(EVEN)
            solid(PANEL, 1.seconds)
          }
          track(TrackContent.Video) {
            placement(ODD)
            solid(TOP_PANEL, 1.seconds)
          }
        }
      val overlap = pixelsOf(ODD)

      at(composition, MIDDLE_SLOT).luma(overlap.left, overlap.top) shouldBe lumaOf(TOP_PANEL)
    }

  @Test
  fun `a composition colour effect reaches the layer`() =
    runTest(timeout = TIMEOUT) {
      val dimmer = Brightness(DIMMER)
      val pixels = pixelsOf(EVEN)
      val primary =
        at(
          compositionOf {
            clip(rows)
            effects { add(dimmer) }
          },
          MIDDLE_SLOT,
        )
      val composition =
        compositionOf {
          clip(rows)
          effects { add(dimmer) }
          track {
            placement(EVEN)
            clip(panel)
          }
        }

      val read = at(composition, MIDDLE_SLOT)
      val inside = read.luma((pixels.left + pixels.right) / 2, (pixels.top + pixels.bottom) / 2)
      withClue("the layer is dimmed") { inside shouldBeLessThan lumaOf(PANEL) }
      read.assertEdges(pixels, primary, inside, "the dimmed layer")
    }

  @Test
  fun `a layer over a primary fading in from the fill stays unfaded`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(EVEN)
      val fading =
        compositionOf {
          clip(rows) { transitionIn(TransitionKind.Dissolve, FADE) }
          fill(Fill.Solid(FILL))
        }
      val composition =
        compositionOf {
          clip(rows) { transitionIn(TransitionKind.Dissolve, FADE) }
          fill(Fill.Solid(FILL))
          track {
            placement(EVEN)
            clip(panel)
          }
        }
      val inside = lumaOf(PANEL)

      at(composition, FADE_SLOT).assertEdges(pixels, at(fading, FADE_SLOT), inside, "the fade's middle")
    }

  private companion object {
    const val RATE = 25
    const val MIDDLE_SLOT = 12
    const val BEFORE_SLOT = 4
    const val INSIDE_SLOT = 8
    const val AFTER_SLOT = 16
    const val LAST_PRIMARY_SLOT = 24
    const val HELD_SLOT = 35
    const val FADE_SLOT = 6
    const val PROBE_STEP = 5
    const val MIN_CONTRAST = 8
    const val DIMMER = 0.6f
    val LAYER_START = 200.milliseconds
    val FADE = 480.milliseconds
    val FRAME = Size(320, 180)
    val TALL = Size(90, 160)
    val FULL = PixelRect(0, 0, 320, 180)
    val EVEN = NormalizedRect(80f / 320, 36f / 180, 240f / 320, 144f / 180)
    val ODD = NormalizedRect(161f / 320, 91f / 180, 301f / 320, 171f / 180)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val PANEL = ArgbColor(0xFFE0E0E0.toInt())
    val TOP_PANEL = ArgbColor(0xFF303030.toInt())
    val FILL = ArgbColor(0xFF6040A0.toInt())
    const val BT709 = 1
    const val WIDE_STEP = 257
  }
}
