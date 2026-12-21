package dev.jordond.filmstrip.media3

import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionBuilder
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidLayerMediaTest {
  private val probe = Media3ExportProbe(Media3RoutePicker.Device)
  private val rate = FrameRate.of(RATE)
  private val spec = ExportSpec().withFrameRate(rate)

  @Test
  fun aLayersEdgesLandOnItsRectAndLeaveThePrimaryOutside() =
    runTest(timeout = TIMEOUT) {
      val read = exported(layered())
      val middleX = (RECT_PX.left + RECT_PX.right) / 2
      val middleY = (RECT_PX.top + RECT_PX.bottom) / 2
      val inside =
        listOf(
          RECT_PX.left + 1 to middleY,
          RECT_PX.right - 2 to middleY,
          middleX to RECT_PX.top + 1,
          middleX to RECT_PX.bottom - 2,
        )
      val outside =
        listOf(
          RECT_PX.left - 2 to middleY,
          RECT_PX.right + 1 to middleY,
          middleX to RECT_PX.top - 2,
          middleX to RECT_PX.bottom + 1,
        )
      inside.forEach { (x, y) -> assertNear(read.code(MIDDLE_SLOT, x, y), LIGHT_CODE, "inside at $x, $y") }
      outside.forEach { (x, y) -> assertNear(read.code(MIDDLE_SLOT, x, y), DARK_CODE, "outside at $x, $y") }
    }

  @Test
  fun aTranslucentLayerMixesTheSharedCodeAtAHalfAndAThird() =
    runTest(timeout = TIMEOUT) {
      val under = exported(primaryAlone()).code(MIDDLE_SLOT)
      val over = exported(layered()).code(MIDDLE_SLOT)
      abs(over - under) shouldBeGreaterThan MIN_CONTRAST
      listOf(HALF, THIRD).forEach { opacity ->
        val mixed = exported(layered(opacity = opacity)).code(MIDDLE_SLOT)
        assertNear(mixed, dissolvedCode(under, over, layerWeightOf(opacity)), "opacity $opacity")
      }
    }

  @Test
  fun aLayersBarsReadThePrimaryAndACroppingClipStopsAtTheRect() =
    runTest(timeout = TIMEOUT) {
      val middleX = (RECT_PX.left + RECT_PX.right) / 2
      val middleY = (RECT_PX.top + RECT_PX.bottom) / 2
      val contained = exported(layered(fit = Fit.Contain))
      assertNear(contained.code(MIDDLE_SLOT, RECT_PX.left + 2, middleY), DARK_CODE, "the bar inside the rect")
      assertNear(contained.code(MIDDLE_SLOT, middleX, middleY), LIGHT_CODE, "the contained picture")

      val cropped = exported(layered(fit = Fit.Crop))
      assertNear(cropped.code(MIDDLE_SLOT, middleX, RECT_PX.top + 1), LIGHT_CODE, "the cropped picture's top")
      assertNear(cropped.code(MIDDLE_SLOT, middleX, RECT_PX.top - 2), DARK_CODE, "above the rect")
      assertNear(cropped.code(MIDDLE_SLOT, middleX, RECT_PX.bottom + 1), DARK_CODE, "below the rect")
    }

  @Test
  fun theSlotsBeforeAndAfterALateLayerReadThePrimary() =
    runTest(timeout = TIMEOUT) {
      val read = exported(layered(start = LAYER_START, length = LAYER_LENGTH))
      assertNear(read.code(BEFORE_SLOT), DARK_CODE, "before the layer")
      assertNear(read.code(INSIDE_SLOT), LIGHT_CODE, "inside the layer")
      assertNear(read.code(AFTER_SLOT), DARK_CODE, "after the layer")
    }

  @Test
  fun aLayerOutlastingThePrimaryDrawsOverItsHeldLastFrame() =
    runTest(timeout = TIMEOUT) {
      val read = exported(layered(length = OUTLASTING))
      val heldSlot = (OUTLASTING.inWholeMilliseconds * RATE / 1000 - 2).toInt()
      assertNear(read.code(heldSlot), LIGHT_CODE, "the layer over the held tail")
      assertNear(read.code(heldSlot, RECT_PX.left - 2, 2), DARK_CODE, "the primary's held frame beside it")
    }

  @Test
  fun twoLayersDrawInListOrder() =
    runTest(timeout = TIMEOUT) {
      val read =
        exported(
          compositionOf {
            primary()
            layer(LIGHT, RECT)
            layer(TOP, NormalizedRect(0.5f, 0.25f, 1f, 0.75f))
          },
        )
      val middleY = (RECT_PX.top + RECT_PX.bottom) / 2
      assertNear(read.code(MIDDLE_SLOT, RECT_PX.left + 4, middleY), LIGHT_CODE, "the first layer alone")
      assertNear(read.code(MIDDLE_SLOT, RECT_PX.right - 4, middleY), TOP_CODE, "the second over the first")
      assertNear(read.code(MIDDLE_SLOT, SIZE.width - 4, middleY), TOP_CODE, "the second alone")
    }

  @Test
  fun aCompositionGradeRunsOnTheLayerAsOnAPrimaryOfItsColour() =
    runTest(timeout = TIMEOUT) {
      val graded =
        exported(
          compositionOf {
            primary()
            layer(LIGHT, RECT)
            effects(listOf(Brightness(DIM)))
          },
        ).code(MIDDLE_SLOT)
      val alone =
        exported(
          compositionOf {
            primary(LIGHT)
            effects(listOf(Brightness(DIM)))
          },
        ).code(MIDDLE_SLOT)
      abs(graded - LIGHT_CODE) shouldBeGreaterThan MIN_CONTRAST
      assertNear(graded, alone, "the graded layer")
    }

  @Test
  fun aLayerOverAPrimaryFadeInIsNotFaded() =
    runTest(timeout = TIMEOUT) {
      val edit =
        compositionOf {
          solid(DARK, PRIMARY_LENGTH) { transitionIn(TransitionKind.Dissolve, FADE) }
          frame(OutputFrame.Fixed(SIZE))
          layer(LIGHT, RECT)
        }
      val read = exported(edit)
      val middle = (FADE.inWholeMilliseconds * RATE / 1000 / 2).toInt()
      assertNear(read.code(middle), LIGHT_CODE, "the layer at the fade's middle slot")
      read.code(middle, 2, 2) shouldBeLessThanOrEqual DARK_CODE - MIN_CONTRAST / 2
    }

  private suspend fun exported(composition: Composition): Frames = Frames(probe.export(composition, spec), rate)

  private fun CompositionBuilder.primary(color: ArgbColor = DARK) {
    solid(color, PRIMARY_LENGTH)
    frame(OutputFrame.Fixed(SIZE))
  }

  private fun CompositionBuilder.layer(
    color: ArgbColor,
    rect: NormalizedRect,
    opacity: Float = 1f,
    start: Duration = Duration.ZERO,
    length: Duration = PRIMARY_LENGTH,
    fit: Fit? = null,
  ) {
    track {
      start(start)
      placement(rect, opacity)
      solid(color, length) { fit?.let { effects { crop(AspectRatio.Portrait, fit = it) } } }
    }
  }

  private fun primaryAlone(): Composition = compositionOf { primary() }

  private fun layered(
    opacity: Float = 1f,
    start: Duration = Duration.ZERO,
    length: Duration = PRIMARY_LENGTH,
    fit: Fit? = null,
  ): Composition =
    compositionOf {
      primary()
      layer(LIGHT, RECT, opacity, start, length, fit)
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
      y: Int = SIZE.height / 2,
    ): Int {
      val bitmap = eightBitFrameAt(file, outputSlotTime(slot.toLong(), rate))
      return Color.green(bitmap.getPixel(x, y))
    }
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
    val OUTLASTING = 1600.milliseconds
    val LAYER_START = 400.milliseconds
    val LAYER_LENGTH = 200.milliseconds
    val FADE = 800.milliseconds
    const val MIDDLE_SLOT = 12
    const val BEFORE_SLOT = 6
    const val INSIDE_SLOT = 12
    const val AFTER_SLOT = 20
    const val HALF = 0.5f
    const val THIRD = 1f / 3
    const val DIM = 0.5f
    const val MIN_CONTRAST = 24
    const val TOLERANCE = 6
  }
}
