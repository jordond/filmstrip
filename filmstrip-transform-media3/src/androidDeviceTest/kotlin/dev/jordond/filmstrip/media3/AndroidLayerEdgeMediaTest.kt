package dev.jordond.filmstrip.media3

import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionBuilder
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TrackBuilder
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidLayerEdgeMediaTest {
  private val probe = Media3ExportProbe(Media3RoutePicker.Device)
  private val rate = FrameRate.of(RATE)
  private val spec = ExportSpec().withFrameRate(rate)

  @Test
  fun aLayerDissolvingInFromBeneathMixesTheSharedCodeAtItsMiddleSlot() =
    runTest(timeout = TIMEOUT) {
      val read = exported(layerOver { solid(LIGHT, LAYER_LENGTH) { transitionIn(edge(TransitionKind.Dissolve)) } })
      val progress = transitionProgressAt(MIDDLE_SLOT.toLong(), IN_SLOTS, EASING)
      val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.In, progress)

      assertNear(read.code(MIDDLE_SLOT), dissolvedCode(DARK_CODE, LIGHT_CODE, weight), "the dissolve in")
      assertNear(read.code(MIDDLE_SLOT, OUTSIDE_X, MIDDLE_Y), DARK_CODE, "the primary outside the rect")
      assertNear(read.code(AFTER_EDGE_SLOT), LIGHT_CODE, "the layer after the edge")
    }

  @Test
  fun aLayerDissolvingOutToBeneathMixesTheSharedCodeAtItsMiddleSlot() =
    runTest(timeout = TIMEOUT) {
      val read = exported(layerOver { solid(LIGHT, LAYER_LENGTH) { transitionOut(edge(TransitionKind.Dissolve)) } })
      val progress = transitionProgressAt(OUT_MIDDLE_SLOT.toLong(), OUT_SLOTS, EASING)
      val weight = layerEdgeWeightOf(1.0, TransitionKind.Dissolve, LayerEdgeSense.Out, progress)

      assertNear(read.code(OUT_MIDDLE_SLOT), dissolvedCode(DARK_CODE, LIGHT_CODE, weight), "the dissolve out")
      assertNear(read.code(BEFORE_EDGE_SLOT), LIGHT_CODE, "the layer before the edge")
    }

  @Test
  fun aWipeFromBeneathRevealsTheLayerFromItsStartEdge() =
    runTest(timeout = TIMEOUT) {
      val kind = TransitionKind.Wipe(TransitionEdge.Start)
      val read = exported(layerOver { solid(LIGHT, LAYER_LENGTH) { transitionIn(edge(kind)) } })
      val edgePx = layerEdgeSpanOf(kind, kind.from, LayerEdgeSense.In, progressIn(), RECT_PX.width).length

      assertNear(read.code(MIDDLE_SLOT, RECT_PX.left + edgePx - MARGIN, MIDDLE_Y), LIGHT_CODE, "the revealed side")
      assertNear(read.code(MIDDLE_SLOT, RECT_PX.left + edgePx + MARGIN, MIDDLE_Y), DARK_CODE, "the side not yet shown")
    }

  @Test
  fun aSlideFromBeneathMovesTheLayerInsideItsRect() =
    runTest(timeout = TIMEOUT) {
      val kind = TransitionKind.Slide(TransitionEdge.Start)
      val read = exported(layerOver { solid(LIGHT, LAYER_LENGTH) { transitionIn(edge(kind)) } })
      val offset = layerEdgeSpanOf(kind, kind.from, LayerEdgeSense.In, progressIn(), RECT_PX.width).shift
      val shownTo = RECT_PX.right + offset

      assertNear(read.code(MIDDLE_SLOT, shownTo - MARGIN, MIDDLE_Y), LIGHT_CODE, "the layer's moved body")
      assertNear(read.code(MIDDLE_SLOT, shownTo + MARGIN, MIDDLE_Y), DARK_CODE, "the primary past its end")
    }

  @Test
  fun aTransitionBetweenTwoLayerClipsMixesInsideTheRectOnly() =
    runTest(timeout = TIMEOUT) {
      val read =
        exported(
          layerOver {
            solid(LIGHT, FIRST_CLIP)
            solid(TOP, SECOND_CLIP) { transitionIn(edge(TransitionKind.Dissolve)) }
          },
        )
      val progress = transitionProgressAt(PAIR_MIDDLE_SLOT.toLong(), PAIR_SLOTS, EASING)

      assertNear(
        read.code(PAIR_MIDDLE_SLOT),
        dissolvedCode(LIGHT_CODE, TOP_CODE, progress),
        "the mix of the layer's two clips",
      )
      assertNear(read.code(PAIR_MIDDLE_SLOT, OUTSIDE_X, MIDDLE_Y), DARK_CODE, "the primary outside the rect")
    }

  @Test
  fun aLoopingLayerLaysItsClipsEveryPassOverThePrimary() =
    runTest(timeout = TIMEOUT) {
      val read =
        exported(
          compositionOf {
            primary()
            track {
              placement(RECT, 1f)
              looping()
              solid(LIGHT, PASS)
              solid(TOP, PASS)
            }
          },
        )

      listOf(
        PASS_SLOT / 2 to LIGHT_CODE,
        PASS_SLOT * 3 / 2 to TOP_CODE,
        PASS_SLOT * 5 / 2 to LIGHT_CODE,
        PASS_SLOT * 7 / 2 to TOP_CODE,
      ).forEach { (slot, code) -> assertNear(read.code(slot), code, "the pass at slot $slot") }
    }

  private fun progressIn(): Double = transitionProgressAt(MIDDLE_SLOT.toLong(), IN_SLOTS, EASING)

  private fun edge(kind: TransitionKind) = Transition(kind, EDGE, EASING)

  private suspend fun exported(composition: Composition): Frames = Frames(probe.export(composition, spec), rate)

  private fun layerOver(layer: TrackBuilder.() -> Unit): Composition =
    compositionOf {
      primary()
      track {
        placement(RECT, 1f)
        layer()
      }
    }

  private fun CompositionBuilder.primary() {
    solid(DARK, PRIMARY_LENGTH)
    frame(OutputFrame.Fixed(SIZE))
  }

  private fun assertNear(
    actual: Int,
    expected: Int,
    clue: String,
  ) {
    withClue("$clue read $actual, expected $expected") { abs(actual - expected) shouldBeLessThanOrEqual TOLERANCE }
  }

  private class Frames(
    private val file: File,
    private val rate: FrameRate,
  ) {
    fun code(
      slot: Int,
      x: Int = SIZE.width / 2,
      y: Int = MIDDLE_Y,
    ): Int = Color.green(eightBitFrameAt(file, outputSlotTime(slot.toLong(), rate)).getPixel(x, y))
  }

  private companion object {
    const val RATE = 25
    val SIZE = Size(320, 240)
    val RECT = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val RECT_PX = PixelRect(80, 60, 240, 180)
    val DARK = ArgbColor(0xFF404040.toInt())
    val LIGHT = ArgbColor(0xFFC0C0C0.toInt())
    val TOP = ArgbColor(0xFF808080.toInt())
    const val DARK_CODE = 0x40
    const val LIGHT_CODE = 0xC0
    const val TOP_CODE = 0x80
    val PRIMARY_LENGTH = 1000.milliseconds
    val LAYER_LENGTH = 1000.milliseconds
    val EDGE: Duration = 400.milliseconds
    val EASING = Easing.EaseInOut
    val FIRST_CLIP = 600.milliseconds
    val SECOND_CLIP = 600.milliseconds
    val PASS = 200.milliseconds
    const val PASS_SLOT = 5
    val IN_SLOTS = 0L..9L
    val OUT_SLOTS = 15L..24L
    val PAIR_SLOTS = 5L..14L
    const val MIDDLE_SLOT = 4
    const val OUT_MIDDLE_SLOT = 19
    const val PAIR_MIDDLE_SLOT = 9
    const val AFTER_EDGE_SLOT = 14
    const val BEFORE_EDGE_SLOT = 8
    const val OUTSIDE_X = 20
    const val MIDDLE_Y = 120
    const val MARGIN = 6
    const val TOLERANCE = 6
  }
}
