package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidOverlayFillMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aCompositionOverlayInABarDrawsOverTheFill() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val inBar = barMark()
      val plain = probe.frame(probe.export(letterboxed(source, emptyList())))
      val marked = probe.frame(probe.export(letterboxed(source, listOf(inBar))))

      val frameSize = plain.frameSize()
      val core = inBar.placedOn(frameSize, BADGE).core(frameSize)
      withClue("the overlay is not placed inside the bar, nothing to measure") { plain.readsFill(core) shouldBe true }

      withClue("the fill was painted over the overlay in the bar") {
        (marked.gainedOver(plain, core) > COVERED) shouldBe true
      }
      withClue("the bar outside the overlay lost the fill's color") { marked.readsFill(core.mirrored()) shouldBe true }
    }

  @Test
  fun aHalfOpaqueOverlayInABarBlendsHalfwayFromTheFill() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val opaque = barMark()
      val half = barMark(opacity = HALF)
      val plain = probe.frame(probe.export(letterboxed(source, emptyList())))
      val full = probe.frame(probe.export(letterboxed(source, listOf(opaque))))
      val blended = probe.frame(probe.export(letterboxed(source, listOf(half))))

      val frameSize = plain.frameSize()
      val core = half.placedOn(frameSize, BADGE).core(frameSize)
      withClue("the overlay is not placed inside the bar, nothing to measure") { plain.readsFill(core) shouldBe true }

      val measured = blended.blendedOver(plain, full, core)
      withClue("the overlay blended $measured of the way from the fill where its opacity is ${half.opacity}") {
        (abs(measured - half.opacity) < ALPHA_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun aSolidFillReachesEveryCornerAndTheCentreOfALeadingGap() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val gap = probe.frame(probe.export(late(source, emptyList())), IN_GAP)

      listOf(MIDDLE, TOP_START, TOP_END, BOTTOM_START, BOTTOM_END).forEach { region ->
        val read = gap.averageAt(region.left, region.top)
        withClue("the gap at (${region.left}, ${region.top}) does not read the fill: $read") {
          gap.readsFill(region) shouldBe true
        }
      }
    }

  @Test
  fun aCompositionOverlayDrawsOverTheFillInALeadingGap() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val mark = probe.watermark(Corner.BottomEnd)
      val plain = probe.frame(probe.export(late(source, emptyList())), IN_GAP)
      val marked = probe.frame(probe.export(late(source, listOf(mark))), IN_GAP)

      val frameSize = plain.frameSize()
      val core = mark.placedOn(frameSize, BADGE).core(frameSize)
      withClue("the frame read is not in the gap, nothing to measure: ${plain.averageAt(core.left, core.top)}") {
        plain.readsFill(core) shouldBe true
      }

      withClue("the fill was painted over the overlay in the gap") {
        (marked.gainedOver(plain, core) > COVERED) shouldBe true
      }
      withClue("the gap outside the overlay lost the fill's color") { marked.readsFill(core.mirrored()) shouldBe true }
    }

  @Test
  fun aCompositionOverlayDrawsOverTheFillInAGapBetweenTwoClips() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val stripped = Composition(listOf(Track(listOf(Clip(source)))), audio = AudioSpec.AudioOnly)
      val soundOnly = MediaSource.ofPath(probe.export(stripped).path)
      val mark = probe.watermark(Corner.BottomEnd)
      val plain = probe.frame(probe.export(between(source, soundOnly, emptyList())), BETWEEN)
      val marked = probe.frame(probe.export(between(source, soundOnly, listOf(mark))), BETWEEN)

      val frameSize = plain.frameSize()
      val core = mark.placedOn(frameSize, BADGE).core(frameSize)
      withClue("the gap does not read the fill at the centre") { plain.readsFill(MIDDLE) shouldBe true }
      withClue("the frame read is not in the gap, nothing to measure") { plain.readsFill(core) shouldBe true }

      withClue("the fill was painted over the overlay in the gap") {
        (marked.gainedOver(plain, core) > COVERED) shouldBe true
      }
      withClue("the gap outside the overlay lost the fill's color") { marked.readsFill(core.mirrored()) shouldBe true }
    }

  @Test
  fun aClipOverlayPushedOffItsClipLeavesTheBarAtTheFill() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val clipSize = probe.frame(File(probe.context.cacheDir, CLIP)).frameSize()
      val flush = probe.watermark(Corner.TopStart, margin = 0f)
      val placed = flush.placedOn(clipSize, BADGE).rectOn(clipSize)
      val pushed = OverlayOffset(0f, -placed.height / 2f)
      val hanging =
        ImageOverlay(
          flush.image,
          flush.position,
          flush.scale,
          animation = OverlayAnimation { OverlayFrame(offset = pushed) },
        )
      val shifted = flush.placedOn(clipSize, BADGE).animatedBy(OverlayFrame(offset = pushed)).rectOn(clipSize)
      withClue("this offset does not push the overlay half off: $shifted") {
        (shifted.top < 0f && shifted.bottom > 0f) shouldBe true
      }

      val onClip =
        Composition(
          listOf(Track(listOf(Clip(source, effects = listOf(hanging))))),
          listOf(squareCrop()),
          fill = FILL,
        )
      val plain = probe.frame(probe.export(letterboxed(source, emptyList())))
      val marked = probe.frame(probe.export(onClip))

      val x = shifted.midX
      val rows = List(COLUMN_ROWS) { (it + 0.5f) / COLUMN_ROWS / 2f }
      val edge = rows.first { !plain.readsFillAt(x, it) }
      val bar = rows.filter { it < edge - EDGE_CLEARANCE }
      withClue("no bar above the clip at $x, nothing to measure") { bar.isNotEmpty() shouldBe true }

      withClue("the half left on the clip was not drawn") {
        rows.any { it >= edge && marked.isBadgeAt(x, it) } shouldBe true
      }
      bar.forEach { y ->
        withClue("the overlay reached the bar at ($x, $y)") {
          marked.readsFillAt(x, y) shouldBe true
        }
      }
    }

  private fun barMark(opacity: Float = 1f) =
    ImageOverlay(ImageSource.ofPath(badgeFile(probe.context).path), Corner.TopStart, BAR_MARGIN, BAR_SCALE, opacity)

  private fun squareCrop(): EffectSpec = Crop(AspectRatio.Square, fit = Fit.Contain)

  private fun letterboxed(
    source: MediaSource,
    effects: List<EffectSpec>,
  ) = Composition(listOf(Track(listOf(Clip(source)))), listOf(squareCrop()) + effects, fill = FILL)

  private fun late(
    source: MediaSource,
    effects: List<EffectSpec>,
  ) = Composition(listOf(Track(listOf(Clip(source)), start = LATE)), effects, fill = FILL)

  private fun between(
    source: MediaSource,
    soundOnly: MediaSource,
    effects: List<EffectSpec>,
  ) = Composition(listOf(Track(listOf(Clip(source), Clip(soundOnly), Clip(source)))), effects, fill = FILL)

  private fun Bitmap.readsFill(region: Region): Boolean =
    (0 until CELLS).all { row ->
      (0 until CELLS).all { column ->
        readsFillAt(
          region.left + (region.right - region.left) * (column + 0.5f) / CELLS,
          region.top + (region.bottom - region.top) * (row + 0.5f) / CELLS,
        )
      }
    }

  private fun Bitmap.readsFillAt(
    fx: Float,
    fy: Float,
  ): Boolean = distance(averageAt(fx, fy), FILL_RGB) < FILL_TOLERANCE

  private fun Region.mirrored() = Region(1f - right, top, 1f - left, bottom)

  private companion object {
    val FILL_ARGB = ArgbColor(0xFF4000C0)
    val FILL = Fill.Solid(FILL_ARGB)
    val FILL_RGB = Triple(Color.red(FILL_ARGB.argb), Color.green(FILL_ARGB.argb), Color.blue(FILL_ARGB.argb))
    const val FILL_TOLERANCE = 40

    const val BAR_MARGIN = 0.02f
    const val BAR_SCALE = 0.12f
    const val HALF = 0.5f

    val LATE = 1.seconds
    val IN_GAP = 500.milliseconds

    val BETWEEN = 3.seconds

    const val COLUMN_ROWS = 60
    const val EDGE_CLEARANCE = 0.04f
  }
}
