package dev.jordond.filmstrip.media3

import android.graphics.Color
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidThroughFillMediaTest {
  private val probe = Media3ExportProbe()
  private val rate = FrameRate.of(RATE)
  private val spec = ExportSpec(heightPx = HEIGHT).withFrameRate(rate)

  @Test
  fun aFadeThroughMixesEachSideTowardTheColourAndLeavesTheClipsUntouchedOutside() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val read =
        exported(
          compositionOf {
            clip(grey)
            clip(grey) { transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) }
          },
        )

      val clip = read.codesAt(5)
      val colour = read.codesAt(24)
      assertSeparated(clip, colour)
      listOf(14, 35).forEach { slot -> assertNear(read.codesAt(slot), clip, READ_TOLERANCE, "slot $slot is the clip") }
      val out = 15..24L
      val into = 25..34L
      listOf(17, 21).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "out slot $slot")
      }
      listOf(27, 31).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(colour, clip, progressAt(slot, into)), READ_TOLERANCE, "in slot $slot")
      }
    }

  @Test
  fun aCompositionEffectLeavesTheColourOfAFadeThroughAsAuthored() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val read =
        exported(
          compositionOf {
            clip(grey)
            clip(grey) { transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) }
            effects(listOf(Brightness(DIM)))
          },
        )

      val authored = Codes(COLOUR.red, COLOUR.green, COLOUR.blue)
      val graded = read.codesAt(5)
      assertNear(read.codesAt(24), authored, AUTHORED_TOLERANCE, "the pure colour slot")
      assertSeparated(graded, authored)
      assertNear(
        read.codesAt(21),
        mixed(graded, authored, progressAt(21, 15..24L)),
        READ_TOLERANCE,
        "a middle slot mixes the graded clip toward the authored colour",
      )
    }

  @Test
  fun aLetterboxedClipsBarFadesByTheSameFigureAsItsPicture() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val read =
        exported(
          compositionOf {
            clip(grey) {
              effects { crop(AspectRatio.Portrait, fit = Fit.Contain) }
              transitionOut(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
            }
            fill(Fill.Solid(ArgbColor.White))
          },
        )

      val bar = Probe(read.width / 2, 2)
      val picture = Probe(read.width / 2, read.height / 2)
      val out = 20..29L
      listOf(bar, picture).forEach { at ->
        val clip = read.codesAt(5, at)
        val colour = read.codesAt(29, at)
        assertSeparated(clip, colour)
        listOf(22, 26).forEach { slot ->
          assertNear(
            read.codesAt(slot, at),
            mixed(clip, colour, progressAt(slot, out)),
            READ_TOLERANCE,
            "$at slot $slot",
          )
        }
      }
    }

  @Test
  fun aFirstClipDissolvesFromTheFillAndALastClipDissolvesToIt() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val read =
        exported(
          compositionOf {
            clip(grey) {
              transitionIn(TransitionKind.Dissolve, 400.milliseconds)
              transitionOut(TransitionKind.Dissolve, 400.milliseconds)
            }
            fill(Fill.Solid(COLOUR))
          },
        )

      val clip = read.codesAt(15)
      val colour = read.codesAt(29)
      assertSeparated(clip, colour)
      val into = 0..9L
      val out = 20..29L
      listOf(2, 6).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(colour, clip, progressAt(slot, into)), READ_TOLERANCE, "in slot $slot")
      }
      listOf(22, 26).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "out slot $slot")
      }
      assertNear(colour, Codes(COLOUR.red, COLOUR.green, COLOUR.blue), AUTHORED_TOLERANCE, "the last frame is the fill")
    }

  @Test
  fun aLastClipsFadeThroughPlaysOverItsTailAndEndsOnTheColour() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val read =
        exported(
          compositionOf { clip(grey) { transitionOut(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) } },
        )

      val clip = read.codesAt(5)
      val colour = read.codesAt(29)
      assertSeparated(clip, colour)
      assertNear(colour, Codes(COLOUR.red, COLOUR.green, COLOUR.blue), AUTHORED_TOLERANCE, "the last frame")
      assertNear(read.codesAt(19), clip, READ_TOLERANCE, "the slot before the tail")
      val out = 20..29L
      listOf(22, 26).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "tail slot $slot")
      }
    }

  @Test
  fun aTrailingPlainSolidFoldsIntoTheColourTheLastClipFadesTo() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val read =
        exported(
          compositionOf {
            clip(grey)
            solid(COLOUR, 400.milliseconds) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
          },
        )

      val clip = read.codesAt(5)
      val colour = read.codesAt(RATE - 1)
      assertSeparated(clip, colour)
      assertNear(colour, Codes(COLOUR.red, COLOUR.green, COLOUR.blue), AUTHORED_TOLERANCE, "the last frame")
      val out = 15..24L
      listOf(17, 21).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "slot $slot")
      }
    }

  @Test
  fun theSlotsOutsideAFadeThroughAreTheFramesOfTheSameEditWithNoTransition() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val plain =
        exported(
          compositionOf {
            clip(grey)
            clip(grey)
          },
        )
      val faded =
        exported(
          compositionOf {
            clip(grey)
            clip(grey) { transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) }
          },
        )

      listOf(0, 5, 14, 35, 49).forEach { slot ->
        withClue("slot $slot outside the fade is the frame of the edit with no transition") {
          faded.pixelsAt(slot).contentEquals(plain.pixelsAt(slot)) shouldBe true
        }
      }
    }

  private fun progressAt(
    slot: Int,
    slots: LongRange,
  ): Double = transitionProgressAt(slot.toLong(), slots, Easing.Linear)

  private fun mixed(
    from: Codes,
    to: Codes,
    progress: Double,
  ): Codes =
    Codes(
      dissolvedCode(from.r, to.r, progress),
      dissolvedCode(from.g, to.g, progress),
      dissolvedCode(from.b, to.b, progress),
    )

  private fun assertNear(
    read: Codes,
    expected: Codes,
    tolerance: Int,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      listOf(read.r - expected.r, read.g - expected.g, read.b - expected.b).forEach {
        (abs(it) <= tolerance) shouldBe true
      }
    }
  }

  private fun assertSeparated(
    clip: Codes,
    colour: Codes,
  ) {
    val widest = maxOf(abs(clip.r - colour.r), abs(clip.g - colour.g), abs(clip.b - colour.b))
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $clip against $colour") {
      (widest * SLOT_WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * READ_TOLERANCE
    }
  }

  private suspend fun exported(composition: Composition): Frames = Frames(probe.export(composition, spec), rate)

  private suspend fun greyClip(length: Duration): MediaSource {
    val edit =
      compositionOf {
        solid(AuthoredColors.MID_GREY, length)
        frame(OutputFrame.Fixed(CLIP_SIZE))
      }
    return MediaSource.ofPath(probe.export(edit, spec).path)
  }

  private data class Codes(
    val r: Int,
    val g: Int,
    val b: Int,
  )

  private data class Probe(
    val x: Int,
    val y: Int,
  )

  private class Frames(
    private val file: File,
    private val rate: FrameRate,
  ) {
    val width: Int get() = codesBitmap(0).width
    val height: Int get() = codesBitmap(0).height

    private fun codesBitmap(slot: Int) = eightBitFrameAt(file, outputSlotTime(slot.toLong(), rate))

    fun pixelsAt(slot: Int): IntArray {
      val bitmap = codesBitmap(slot)
      return IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
      }
    }

    fun codesAt(
      slot: Int,
      at: Probe? = null,
    ): Codes {
      val bitmap = codesBitmap(slot)
      val pixel = bitmap.getPixel(at?.x ?: (bitmap.width / 2), at?.y ?: (bitmap.height / 2))
      return Codes(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
    }
  }

  private companion object {
    const val RATE = 25
    const val HEIGHT = 240
    val CLIP_SIZE = Size(320, 240)
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    const val DIM = 0.5f
    const val READ_TOLERANCE = 4
    const val AUTHORED_TOLERANCE = 8
    const val SLOT_WEIGHT_STEP = 0.1
  }
}
