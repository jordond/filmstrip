@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import dev.jordond.filmstrip.webcodecs.internal.preview.readFrame
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import dev.jordond.filmstrip.webcodecs.internal.render.LayerSide
import dev.jordond.filmstrip.webcodecs.internal.solidSample
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class BrowserLayerPassMediaTest {
  private val under = MediaSource.Solid(UNDER, LENGTH)
  private val over = MediaSource.Solid(OVER, LENGTH)
  private val top = MediaSource.Solid(TOP, LENGTH)
  private val tall = MediaSource.Uri("layer-pass-tall")

  @Test
  fun aLayerAtAThirdMixesTheSharedCode() = runTest { assertMixAt(1f / 3) }

  @Test
  fun aLayerAtASeventhMixesTheSharedCode() = runTest { assertMixAt(1f / 7) }

  @Test
  fun aLayerAtFiveSeventhsMixesTheSharedCode() = runTest { assertMixAt(5f / 7) }

  @Test
  fun twoLayersMixInListOrder() =
    runTest {
      val frame =
        frameOf(
          layered(LayerPlacement(WIDE), over),
          layered(LayerPlacement(NARROW, HALF), top),
        )
      val below = dissolvedRgb(rgbOf(UNDER.argb), rgbOf(OVER.argb), 1.0)
      val expected = dissolvedRgb(below, rgbOf(TOP.argb), layerWeightOf(HALF))

      withClue("the overlap") { frame.pixel(MIDDLE_X, MIDDLE_Y).isNear(expected, CODE) shouldBe true }
      withClue("the first layer beside the second") {
        frame.pixel(WIDE_ONLY_X, MIDDLE_Y).isNear(rgbOf(OVER.argb), CODE) shouldBe true
      }
    }

  @Test
  fun aRectEdgeAtAnOddColumnLandsOnTheSharedPixels() =
    runTest {
      val reads = readsOf(listOf(layered(LayerPlacement(ODD), over)))
      val rect = reads.scissors.single()
      val y = (rect.top + rect.bottom) / 2
      val x = (rect.left + rect.right) / 2

      rect shouldBe layerRectOf(LayerPlacement(ODD), FRAME).inWholePixelsOf(FRAME)
      withClue("the rect's origin column ${rect.left}") { (rect.left % 2) shouldBe 1 }
      val inside = listOf(rect.left to y, rect.right - 1 to y, x to rect.top, x to rect.bottom - 1)
      val outside = listOf(rect.left - 1 to y, rect.right to y, x to rect.top - 1, x to rect.bottom)
      inside.forEach { (px, py) ->
        withClue("inside at $px, $py") { reads.frame.pixel(px, py).isNear(rgbOf(OVER.argb), CODE) shouldBe true }
      }
      outside.forEach { (px, py) ->
        withClue("outside at $px, $py") { reads.frame.pixel(px, py).isNear(rgbOf(UNDER.argb), CODE) shouldBe true }
      }
    }

  @Test
  fun barsInsideTheRectReadThePrimaryAndACroppingClipStopsAtTheRect() =
    runTest {
      val contained = readsOf(listOf(layered(LayerPlacement(WIDE), tall)))
      val rect = contained.scissors.single()
      val y = (rect.top + rect.bottom) / 2
      val x = (rect.left + rect.right) / 2
      withClue("the bar at the rect's left edge") {
        contained.frame.pixel(rect.left, y).isNear(rgbOf(UNDER.argb), CODE) shouldBe true
      }
      withClue("the picture in the middle") { contained.frame.pixel(x, y).isNear(GREY, CODE) shouldBe true }

      val cropping =
        Track(listOf(Clip(tall, effects = listOf(Scale(rect.height, Fit.Crop)))), placement = LayerPlacement(WIDE))
      val cropped = readsOf(listOf(cropping)).frame
      withClue("the cropped clip covers the rect") {
        cropped.pixel(x, rect.top).isNear(GREY, CODE) shouldBe true
        cropped.pixel(x, rect.bottom - 1).isNear(GREY, CODE) shouldBe true
      }
      withClue("and stops at it") {
        cropped.pixel(x, rect.top - 1).isNear(rgbOf(UNDER.argb), CODE) shouldBe true
        cropped.pixel(x, rect.bottom).isNear(rgbOf(UNDER.argb), CODE) shouldBe true
      }
    }

  private suspend fun assertMixAt(opacity: Float) {
    val frame = frameOf(layered(LayerPlacement(WIDE, opacity), over))
    val weight = layerWeightOf(opacity)
    val expected = dissolvedRgb(rgbOf(UNDER.argb), rgbOf(OVER.argb), weight)
    val mirrored = dissolvedRgb(rgbOf(UNDER.argb), rgbOf(OVER.argb), 1 - weight)
    val read = frame.pixel(MIDDLE_X, MIDDLE_Y)

    withClue("the fixture cannot tell the mirrored weight from the right one") {
      (expected.distanceTo(mirrored) > 2 * CODE) shouldBe true
    }
    withClue("opacity $opacity read $read where the shared mix is $expected") {
      read.isNear(expected, CODE) shouldBe true
    }
    withClue("the surround") { frame.pixel(1, 1).isNear(rgbOf(UNDER.argb), CODE) shouldBe true }
  }

  private fun layered(
    placement: LayerPlacement,
    source: MediaSource,
  ): Track = Track(listOf(Clip(source)), placement = placement)

  private suspend fun frameOf(vararg layers: Track): PreviewFrame = readsOf(layers.toList()).frame

  private suspend fun readsOf(layers: List<Track>): Reads {
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(under)))) + layers,
        audio = AudioSpec.Remove,
        frame = OutputFrame.Fixed(FRAME),
      )
    val infos =
      composition.tracks
        .flatMap { it.clips }
        .associate { it.source to infoOf(it.source) }
    val render = transitionLoweringOf(composition, infos).render
    val compositor = BrowserCompositor.create(render.width, render.height, composition.fill)
    val samples = mutableListOf<VideoSample>()
    try {
      val us = render.slotUs(SLOT)
      val sides =
        render.layers.map { layer ->
          val clip = layer.clipAt(SLOT) ?: error("the layer draws nothing at slot $SLOT")
          LayerSide(layer, clip, sampleOf(clip.source).also { samples += it })
        }
      val primary = render.clips.single()
      compositor.clip(primary)
      compositor.draw(
        sampleOf(primary.source).also { samples += it },
        us,
        render.compositionOverlays,
        render.compositionPasses,
        render.compositionPassesOverOverlays,
        layers = sides,
      )
      return Reads(compositor.readFrame(render, us), render.layers.map { it.scissor })
    } finally {
      samples.forEach { it.close() }
      compositor.release()
    }
  }

  private fun infoOf(source: MediaSource): MediaInfo =
    when (source) {
      is MediaSource.Solid -> solidMediaInfoOf(source)
      else -> BrowserPlanSupport.infoOf(TALL)
    }

  private fun sampleOf(source: MediaSource): VideoSample =
    when (source) {
      is MediaSource.Solid -> solidSample(source)
      else -> greyFrame(0, TALL.width, TALL.height)
    }

  private class Reads(
    val frame: PreviewFrame,
    val scissors: List<PixelRect>,
  )

  private fun PreviewFrame.pixel(
    x: Int,
    y: Int,
  ): Rgb = at((x + HALF_PIXEL) / size.width, (y + HALF_PIXEL) / size.height)

  private fun Rgb.distanceTo(other: Rgb): Int =
    maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))

  private companion object {
    val FRAME = Size(160, 90)
    val TALL = Size(36, 64)
    val LENGTH = 1.seconds
    val UNDER = ArgbColor(0xFF3C64A0.toInt())
    val OVER = ArgbColor(0xFFC8A03C.toInt())
    val TOP = ArgbColor(0xFF2896C8.toInt())
    val GREY = Rgb(120, 120, 120)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val NARROW = NormalizedRect(0.5f, 0.3f, 0.7f, 0.7f)
    val ODD = NormalizedRect(33f / 160, 21f / 90, 121f / 160, 71f / 90)
    const val SLOT = 3L
    const val HALF = 0.5f
    const val MIDDLE_X = 96
    const val MIDDLE_Y = 45
    const val WIDE_ONLY_X = 60
    const val CODE = 1
    const val HALF_PIXEL = 0.5
  }
}
