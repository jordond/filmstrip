package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.camcorder.Camcorder
import dev.jordond.filmstrip.effects.filters.camcorder.CamcorderOsd
import dev.jordond.filmstrip.effects.filters.camcorder.OsdCorner
import dev.jordond.filmstrip.effects.filters.camcorder.OsdElement
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayPosition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class AppleCamcorderOverOverlayHardwareTest {
  private val components =
    ComponentRegistry
      .Builder()
      .addEffectResolver(BuiltInEffectResolver())
      .addEffectResolver(FilterEffectResolver())
      .build()

  @Test
  fun `a display above the overlays shows over an overlay covering the clip`() =
    runTest(timeout = TIMEOUT) {
      val above = Camcorder(LABEL.elements, textSize = LABEL.textSize, aboveOverlays = true)

      val frame = drawnFrameOf(listOf(above, cover()))
      val raster = OSD.rasterAt(Duration.ZERO, frame.width, frame.height)

      var lit = 0
      var widest = 0
      for (y in 0 until frame.height) {
        for (x in 0 until frame.width) {
          val argb = raster.argbAt(x, y)
          if (argb == CLEAR) continue
          lit++
          widest = maxOf(widest, frame.atPixel(x, y).gapTo(argb))
        }
      }
      lit shouldBeGreaterThan 0
      withClue("the widest gap to the label over $lit lit pixels") { widest shouldBeLessThan LIT_CODES }
    }

  @Test
  fun `a display beneath the overlays is hidden by an overlay covering the clip`() =
    runTest(timeout = TIMEOUT) {
      val frame = drawnFrameOf(listOf(LABEL, cover()))
      val covered = drawnFrameOf(listOf(cover()))
      val raster = OSD.rasterAt(Duration.ZERO, frame.width, frame.height)

      var lit = 0
      var widest = 0
      for (y in 0 until frame.height) {
        for (x in 0 until frame.width) {
          if (raster.argbAt(x, y) == CLEAR) continue
          lit++
          val read = frame.atPixel(x, y)
          val wanted = covered.atPixel(x, y)
          widest = maxOf(widest, abs(read.first - wanted.first), abs(read.second - wanted.second))
          widest = maxOf(widest, abs(read.third - wanted.third))
        }
      }
      lit shouldBeGreaterThan 0
      withClue("the widest gap to the covered frame over $lit lit pixels") { widest shouldBeLessThan COVERED_CODES }
    }

  private suspend fun drawnFrameOf(effects: List<EffectSpec>): FrameProbe {
    val edit = Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(fixture(CLIP)), effects = effects)))))
    val resolved = avFoundationExportEngine(components).resolve(edit, ExportSpec())
    return withContext(Dispatchers.Default) {
      val graph = resolved.shouldBeInstanceOf<ResolveResult.Resolved>().composition.toAvComposition()
      frameOf(graph.composition, graph.videoComposition, Duration.ZERO)
    }
  }

  private fun cover(): ImageOverlay =
    ImageOverlay(
      ImageSource.ofBytes(solidPng(COVER_PX, COVER_PX, Triple(COVER_RED, COVER_GREEN, COVER_BLUE))),
      OverlayPosition.Centered(Anchor.Center),
      scale = COVER_SCALE,
    )

  private fun FrameProbe.atPixel(
    x: Int,
    y: Int,
  ): Triple<Int, Int, Int> = at((x + 0.5f) / width, (y + 0.5f) / height)

  private fun Triple<Int, Int, Int>.gapTo(argb: Int): Int =
    maxOf(
      abs(first - (argb shr RED_SHIFT and BYTE)),
      abs(second - (argb shr GREEN_SHIFT and BYTE)),
      abs(third - (argb and BYTE)),
    )

  private companion object {
    val TIMEOUT = 3.minutes
    const val CLIP = "apple_export_a.mp4"
    val LABEL = Camcorder(listOf(OsdElement.Label("CH 03", OsdCorner.TopRight)), textSize = 0.1f)
    val OSD = CamcorderOsd(LABEL, FrameRate.of(30))
    const val COVER_PX = 64
    const val COVER_SCALE = 3f
    const val COVER_RED = 0x40
    const val COVER_GREEN = 0x60
    const val COVER_BLUE = 0x80
    const val CLEAR = 0
    const val BYTE = 0xFF
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val LIT_CODES = 8
    const val COVERED_CODES = 3
  }
}
