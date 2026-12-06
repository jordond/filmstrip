package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.invert
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Probe
import dev.jordond.filmstrip.ffmpeg.support.WrittenFrames
import dev.jordond.filmstrip.ffmpeg.support.assertCodesNear
import dev.jordond.filmstrip.ffmpeg.support.assertCodesSeparated
import dev.jordond.filmstrip.ffmpeg.support.authoredCodes
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.mixedCodes
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegDissolveMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))

  private class Written(
    val slots: Long,
    val windows: List<ResolvedTransition>,
    val closing: ResolvedTransition?,
    val frames: WrittenFrames,
  )

  private suspend fun written(
    composition: Composition,
    sources: List<MediaSource>,
  ): Written {
    val lowered = fixture.plannedLowering(composition, spec, sources)
    val track =
      withClue("the plan: ${lowered.export.verdict}") {
        lowered.export.composition
          .shouldNotBeNull()
          .tracks
          .first()
      }
    val windows =
      track.clips.mapNotNull { clip ->
        clip.transitionIn?.takeIf { it.partner is TransitionPartner.Clip && !it.slots.isEmpty() }
      }
    val frames = fixture.writtenFrames(fixture.plannedRun(composition, spec))
    val closing = track.clips.last().transitionOut
    return Written(
      lowered.graph
        .shouldNotBeNull()
        .videoSlots
        .shouldNotBeNull(),
      windows,
      closing,
      frames,
    )
  }

  private fun clipOf(
    color: ArgbColor,
    length: Duration = ONE_SECOND,
  ): MediaSource = MediaSource.ofPath(flatClip(color, length, CLIP_SIZE, RATE).absolutePath)

  private fun Written.assertWindow(
    window: ResolvedTransition,
    outgoingAt: Int,
    incomingAt: Int,
    tolerance: Int = READ_TOLERANCE,
    probe: Probe = Probe(frames.size.width / 2, frames.size.height / 2),
  ) {
    val outgoing = frames.codesAt(outgoingAt, probe)
    val incoming = frames.codesAt(incomingAt, probe)
    assertCodesSeparated(outgoing, incoming, tolerance)
    val first = window.slots.first.toInt()
    val last = window.slots.last.toInt()
    assertCodesNear(frames.codesAt(first - 1, probe), outgoing, tolerance, "the slot before is the outgoing clip")
    assertCodesNear(frames.codesAt(last + 1, probe), incoming, tolerance, "the slot after is the incoming clip")
    assertCodesNear(frames.codesAt(last, probe), incoming, tolerance, "the last window slot is the incoming clip")
    val count = last - first + 1
    listOf(first + count / 4, first + count / 2, first + 3 * count / 4).forEach { slot ->
      val share = transitionProgressAt(slot.toLong(), window.slots, window.easing)
      assertCodesNear(
        frames.codesAt(slot, probe),
        mixedCodes(outgoing, incoming, share),
        tolerance,
        "slot $slot at $share",
      )
    }
  }

  @Test
  fun `two videos dissolve over the overlap and sit pure on either side`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        }

      val read = written(composition, listOf(first, second))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.slots shouldBe 2L * RATE - WINDOW_SLOTS
      read.windows shouldHaveSize 1
      read.windows.single().slots shouldBe 15L..24L
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30)
    }

  @Test
  fun `a video dissolves into a solid that carries an effect`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val held = MediaSource.Solid(MAGENTA, 800.milliseconds)
      val composition =
        compositionOf {
          clip(first)
          solid(MAGENTA, 800.milliseconds) {
            effects { invert() }
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      val read = written(composition, listOf(first, held))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.windows shouldHaveSize 1
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30)
    }

  @Test
  fun `a clip with a dissolve on both ends sits pure between them`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val third = clipOf(PURPLE)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Dissolve, WINDOW) }
          clip(third) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        }

      val read = written(composition, listOf(first, second, third))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.slots shouldBe 3L * RATE - 2 * WINDOW_SLOTS
      read.windows shouldHaveSize 2
      read.assertWindow(read.windows[0], outgoingAt = 5, incomingAt = 27)
      read.assertWindow(read.windows[1], outgoingAt = 27, incomingAt = 50)
    }

  @Test
  fun `a last clip dissolved into dissolves on to the colour it carries as its transition out`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first)
          clip(second) {
            transitionIn(TransitionKind.Dissolve, WINDOW)
            transitionOut(TransitionKind.FadeThrough(MAGENTA), WINDOW * 2)
          }
        }

      val read = written(composition, listOf(first, second))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 27)
      val clip = read.frames.codesAt(27)
      val colour = read.frames.codesAt(read.slots.toInt() - 1)
      assertCodesSeparated(clip, colour, READ_TOLERANCE)
      assertCodesNear(colour, authoredCodes(MAGENTA), AUTHORED_TOLERANCE, "the last frame is the colour")
      val closing = read.closing.shouldNotBeNull()
      closing.slots shouldBe (read.slots - WINDOW_SLOTS)..(read.slots - 1)
      listOf(closing.slots.first + 2, closing.slots.first + 5).forEach { slot ->
        val share = transitionProgressAt(slot, closing.slots, closing.easing)
        assertCodesNear(
          read.frames.codesAt(slot.toInt()),
          mixedCodes(clip, colour, share),
          READ_TOLERANCE,
          "tail $slot",
        )
      }
    }

  @Test
  fun `a ramped clip dissolves on the slots its ramp lays`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val ramped = clipOf(CYAN, 2.seconds)
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 2.0), SpeedPoint(2.seconds, 1.0)))
      val composition =
        compositionOf {
          clip(first)
          clip(ramped) {
            speed(ramp)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      val read = written(composition, listOf(first, ramped))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30)
    }

  @Test
  fun `a looping primary dissolves on every pass`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val bed = File.createTempFile("filmstrip-bed", ".wav").also { it.deleteOnExit() }
      val sine = "sine=d=${LOOP_RUN.toDouble(DurationUnit.SECONDS)}"
      ProcessBuilder(hostFfmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", sine, bed.path).start().waitFor() shouldBe 0
      val composition =
        Composition(
          listOf(
            Track(
              listOf(Clip(first), Clip(second, transitionIn = Transition(TransitionKind.Dissolve, WINDOW))),
              looping = true,
            ),
            Track(listOf(Clip(MediaSource.ofPath(bed.path))), content = TrackContent.Audio),
          ),
        )

      val read = written(composition, listOf(first, second, MediaSource.ofPath(bed.path)))

      read.frames.frames shouldHaveSize read.slots.toInt()
      (read.windows.size >= 2) shouldBe true
      read.windows.forEach { window ->
        read.assertWindow(
          window,
          outgoingAt = window.slots.first.toInt() - 3,
          incomingAt =
            window.slots.last.toInt() + 3,
        )
      }
    }

  @Test
  fun `bars on one side dissolve in the colour the fill paints`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first) { effects { crop(AspectRatio.Portrait, fit = Fit.Crop) } }
          clip(second) {
            effects { crop(AspectRatio.Portrait, fit = Fit.Contain) }
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
          fill(Fill.Solid(WHITE))
        }

      val read = written(composition, listOf(first, second))

      val size = read.frames.size
      val bar = Probe(size.width / 2, 2)
      read.frames.frames shouldHaveSize read.slots.toInt()
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30, FLATTENED_TOLERANCE, bar)
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30, FLATTENED_TOLERANCE)
      assertCodesNear(read.frames.codesAt(30, bar), authoredCodes(WHITE), AUTHORED_TOLERANCE, "the bar is the fill")
    }

  @Test
  fun `a composition effect under the fill draws on both sides of the dissolve`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Dissolve, WINDOW) }
          effects { invert() }
        }

      val read = written(composition, listOf(first, second))

      read.frames.frames shouldHaveSize read.slots.toInt()
      read.assertWindow(read.windows.single(), outgoingAt = 5, incomingAt = 30)
      val plain = written(compositionOf { clip(first) }, listOf(first))
      assertCodesSeparated(read.frames.codesAt(5), plain.frames.codesAt(5), READ_TOLERANCE)
    }

  private companion object {
    const val RATE = 25
    val ONE_SECOND = 1.seconds
    val WINDOW = 400.milliseconds
    const val WINDOW_SLOTS = 10L
    val LOOP_RUN = 3.seconds
    val CLIP_SIZE = Size(320, 192)
    const val READ_TOLERANCE = 2
    const val OVERLAY_ROUNDING = 1
    const val FLATTENED_TOLERANCE = READ_TOLERANCE + OVERLAY_ROUNDING
    const val AUTHORED_TOLERANCE = 4
    val RED = ArgbColor(0xFFE02020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
    val PURPLE = ArgbColor(0xFF6020A0.toInt())
    val MAGENTA = ArgbColor(0xFFFF00FF.toInt())
    val WHITE = ArgbColor(0xFFFFFFFF.toInt())
  }
}
