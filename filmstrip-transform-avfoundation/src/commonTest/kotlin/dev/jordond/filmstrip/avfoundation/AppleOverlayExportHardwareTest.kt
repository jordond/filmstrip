package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.imageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.effects.overlay.textOverlay
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.style.TextStyle
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The composite half of the pipeline, exported for real.
 *
 * The placement arithmetic is asserted in `filmstrip-effects`, where it is pure. What these cover
 * is that a composited chain survives a whole export. The frames render, the file is written, and
 * the plan does not quietly refuse the effect on the way.
 *
 * The fade reads the written file back, since a property that changes per frame is one nothing
 * upstream of the encoder can prove arrived. So do the letterbox cases, which check an overlay draws
 * over a solid fill's bars and gaps and that a clip overlay stays on its clip.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleOverlayExportHardwareTest : AppleOverlayExportCase() {
  @Test
  fun `burns a watermark into every corner`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      Corner.entries.forEach { corner ->
        val composition =
          compositionOf {
            clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
            effects { imageOverlay(ImageSource.ofBytes(RED_PNG), corner, margin = 0.04f, scale = 0.2f) }
          }

        val output = temporaryPath("watermark-$corner")
        val success = exported(composition, ExportSpec(heightPx = 180), output)
        success.info.video!!.displaySize shouldBe Size(320, 180)
        remove(output)
      }
    }

  @Test
  fun `burns text into the frame`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
          effects { textOverlay("filmstrip", TextStyle(fontSize = 0.12f, backgroundColor = BLACK)) }
        }

      val output = temporaryPath("text")
      val success = exported(composition, ExportSpec(heightPx = 180), output)

      success.info.video!!.displaySize shouldBe Size(320, 180)
      remove(output)
    }

  @Test
  fun `dims the whole frame`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
          effects { brightness(0.5f) }
        }

      val output = temporaryPath("brightness")
      exported(composition, ExportSpec(heightPx = 180), output)
      remove(output)
    }

  // Whether the overlay is drawn on a given frame is asserted step by step in filmstrip-effects,
  // where it is pure. This is the check that a timed overlay reaches the encoder at all instead of
  // being refused while planning.
  @Test
  fun `exports a watermark that appears for part of the composition`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape))
          effects {
            imageOverlay(
              ImageSource.ofBytes(RED_PNG),
              Corner.TopEnd,
              visibleDuring = TimeRange(500.milliseconds, 1_500.milliseconds),
            )
          }
        }

      val verdict = withContext(Dispatchers.Default) { filmstrip.plan(composition, ExportSpec(heightPx = 180)) }
      verdict.shouldBeInstanceOf<Verdict.Capable>()

      val output = temporaryPath("timed-watermark")
      exported(composition, ExportSpec(heightPx = 180), output)
      remove(output)
    }

  // Read inside the written file at a quarter and three quarters of the ramp. Both ends of a ramp
  // agree whether the opacity is added or multiplied in, so only the middle says which one ran, and
  // the expectation comes from the shared sampler rather than from a number copied out of it.
  @Test
  fun `burns a fade into the middle of its ramp`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      val faded = watermark(fade(inDuration = RAMP))
      val bare = exportOf(landscape, null, "fade-bare")
      val opaque = exportOf(landscape, watermark(null), "fade-opaque")
      val ramped = exportOf(landscape, faded, "fade-ramp")
      val rect = faded.placedOn(OUTPUT, RASTER).rectOn(OUTPUT)

      RAMP_POINTS.forEach { time ->
        val opacity =
          withClue("the watermark was not drawn at $time") {
            faded.frameAt(time, SPAN).shouldNotBeNull()
          }.opacity
        val (whole, moved) = coveredBy(rect, frameOf(opaque, time), frameOf(ramped, time), frameOf(bare, time))

        withClue("the opaque watermark only moved $whole of the frame, so no fade is measurable") {
          (whole > FLOOR).shouldBeTrue()
        }
        withClue("a fade at $time moved $moved of a full $whole") {
          moved shouldBe (opacity * whole plusOrMinus whole * DRIFT)
        }
      }

      listOf(bare, opaque, ramped).forEach(::remove)
    }

  @Test
  fun `refuses a watermark whose image cannot be read`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture(LANDSCAPE)

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape))
          effects { imageOverlay(ImageSource.of("/nonexistent/badge.png"), Corner.TopStart) }
        }

      val verdict = withContext(Dispatchers.Default) { filmstrip.plan(composition, ExportSpec(heightPx = 180)) }
      val incapable = verdict.shouldBeInstanceOf<Verdict.Incapable>()
      incapable.reasons
        .single()
        .shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        .specId shouldBe
        EffectIds.IMAGE_OVERLAY
    }

  // Half the badge is pushed off the clip's own frame, so that half must not land in the bar beside
  // it. The half still on the clip is read too, or a badge that never drew would pass.
  @Test
  fun `cuts a clip overlay pushed off its clip at the clip's edge`() =
    runTest(timeout = TIMEOUT) {
      val portrait = fixture(PORTRAIT)
      val source = frameOf(portrait)
      val clipFrame = Size(source.width, source.height)
      val authored = ImageOverlay(ImageSource.ofBytes(RED_PNG), Corner.TopStart, scale = CLIP_BADGE_SCALE)
      val placed = authored.placedOn(clipFrame, RASTER)
      val unmoved = placed.rectOn(clipFrame)
      val push = OverlayFrame(offset = OverlayOffset(-(unmoved.left + unmoved.width / 2f), 0f))
      val badge =
        ImageOverlay(authored.image, authored.position, scale = authored.scale, animation = OverlayAnimation { push })
      val rect = placed.animatedBy(push).rectOn(clipFrame)
      withClue("the badge at $rect does not straddle the clip's edge") {
        (rect.left < 0f && rect.right > 0f).shouldBeTrue()
      }

      val box = letterboxed(portrait, "clip-overlay-off", clipOverlay = badge)

      // The picture spans the output's full height, so a clip's y is the output's y and only x moves.
      val drawn = frameOf(box.path, MIDDLE)
      // Read halfway between the clip's left edge and the badge's right edge.
      assertClose(drawn.average(box.bar + rect.right * box.picture / 2f, rect.middleY), RED, "the badge on the clip")
      assertClose(drawn.average(box.bar + rect.left * box.picture / 2f, rect.middleY), tealDrawn, "the bar beside it")
      remove(box.path)
    }

  private suspend fun exportOf(
    landscape: String,
    overlay: ImageOverlay?,
    name: String,
  ): String {
    val composition =
      compositionOf {
        clip(MediaSource.of(landscape)) { trim(0.seconds, CLIP) }
        if (overlay != null) effects { add(overlay) }
      }
    val output = temporaryPath(name)
    exported(composition, SPEC, output)
    return output
  }

  /**
   * How far [opaque] and [ramped] each moved away from [plain] inside [rect], over one grid of
   * patches.
   *
   * Compositing over a fixed background moves each channel by the overlay's opacity times something
   * the opacity does not appear in, so the total is that opacity times what a fully opaque draw
   * moved. That holds in the buffer's own codes an SDR overlay blends on, so every reading is carried
   * back into the codes the file was written with. A patch the opaque draw leaves alone is dropped rather than
   * counted as encoder noise, and the patches it keeps are the ones both sums run over, so a patch
   * cannot land in one and not the other.
   *
   * @return What the opaque draw moved, and what the ramped one moved.
   */
  private fun coveredBy(
    rect: NormalizedRect,
    opaque: FrameProbe,
    ramped: FrameProbe,
    plain: FrameProbe,
  ): Pair<Float, Float> {
    var whole = 0f
    var moved = 0f
    for (row in 0 until CELLS) {
      for (column in 0 until CELLS) {
        val x = rect.left + rect.width * (column + 0.5f) / CELLS
        val y = rect.top + rect.height * (row + 0.5f) / CELLS
        val base = plain.average(x, y)
        val gap = gapBetween(opaque.average(x, y), base)
        if (gap <= CELL_FLOOR) continue
        whole += gap
        moved += gapBetween(ramped.average(x, y), base)
      }
    }
    return whole to moved
  }

  private fun gapBetween(
    drawn: Triple<Int, Int, Int>,
    plain: Triple<Int, Int, Int>,
  ): Float {
    val over = drawn.inBufferCodes()
    val under = plain.inBufferCodes()
    return over.indices.sumOf { abs(over[it] - under[it]).toDouble() }.toFloat()
  }

  private companion object {
    const val CELLS = 8
    const val DRIFT = 0.08f
    const val CELL_FLOOR = 0.02f
    const val FLOOR = 10f
  }
}
