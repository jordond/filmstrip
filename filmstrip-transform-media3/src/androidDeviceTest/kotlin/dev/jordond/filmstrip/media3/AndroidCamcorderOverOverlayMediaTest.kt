package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.filters.camcorder.Camcorder
import dev.jordond.filmstrip.effects.filters.camcorder.CamcorderOsd
import dev.jordond.filmstrip.effects.filters.camcorder.OsdCorner
import dev.jordond.filmstrip.effects.filters.camcorder.OsdElement
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayPosition
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration

class AndroidCamcorderOverOverlayMediaTest {
  private val probe = Media3ExportProbe { filters() }
  private val rendered = RenderedFrames(probe.context)

  @Test
  fun aDisplayAboveTheOverlaysShowsOverAnOverlayCoveringTheClip() =
    runTest(timeout = TIMEOUT) {
      val above = Camcorder(LABEL.elements, textSize = LABEL.textSize, aboveOverlays = true)

      val frame = frameOf(listOf(above, cover()))
      val raster = OSD.rasterAt(Duration.ZERO, frame.width, frame.height)

      var lit = 0
      var widest = 0
      for (y in 0 until frame.height) {
        for (x in 0 until frame.width) {
          val argb = raster.argbAt(x, y)
          if (argb == CLEAR) continue
          lit++
          widest = maxOf(widest, frame.gapAt(x, y, argb))
        }
      }
      lit shouldBeGreaterThan 0
      withClue("the widest gap to the label over $lit lit pixels") { widest shouldBeLessThan LIT_CODES }
    }

  @Test
  fun aDisplayBeneathTheOverlaysIsHiddenByAnOverlayCoveringTheClip() =
    runTest(timeout = TIMEOUT) {
      val frame = frameOf(listOf(LABEL, cover()))
      val covered = frameOf(listOf(cover()))
      val raster = OSD.rasterAt(Duration.ZERO, frame.width, frame.height)

      var lit = 0
      var widest = 0
      for (y in 0 until frame.height) {
        for (x in 0 until frame.width) {
          if (raster.argbAt(x, y) == CLEAR) continue
          lit++
          widest = maxOf(widest, frame.gapAt(x, y, covered.getPixel(x, y)))
        }
      }
      lit shouldBeGreaterThan 0
      withClue("the widest gap to the covered frame over $lit lit pixels") { widest shouldBeLessThan COVERED_CODES }
    }

  private suspend fun frameOf(effects: List<EffectSpec>): Bitmap =
    rendered.frameAt(Composition(listOf(Track(listOf(Clip(probe.fixture(), effects = effects))))))

  private fun cover(): ImageOverlay {
    val file = File(probe.context.cacheDir, "camcorder-cover.png")
    if (!file.exists()) {
      val bitmap = Bitmap.createBitmap(COVER_PX, COVER_PX, Bitmap.Config.ARGB_8888)
      bitmap.eraseColor(COVER_COLOR)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    return ImageOverlay(ImageSource.ofPath(file.path), OverlayPosition.Centered(Anchor.Center), scale = COVER_SCALE)
  }

  private fun Bitmap.gapAt(
    x: Int,
    y: Int,
    argb: Int,
  ): Int {
    val pixel = getPixel(x, y)
    return maxOf(
      abs(Color.red(pixel) - Color.red(argb)),
      abs(Color.green(pixel) - Color.green(argb)),
      abs(Color.blue(pixel) - Color.blue(argb)),
    )
  }

  private companion object {
    val LABEL = Camcorder(listOf(OsdElement.Label("CH 03", OsdCorner.TopRight)), textSize = 0.1f)
    val OSD = CamcorderOsd(LABEL, FrameRate.of(30))
    const val COVER_PX = 64
    const val COVER_SCALE = 3f
    const val COVER_COLOR = 0xFF406080.toInt()
    const val CLEAR = 0
    const val LIT_CODES = 8
    const val COVERED_CODES = 3
  }
}
