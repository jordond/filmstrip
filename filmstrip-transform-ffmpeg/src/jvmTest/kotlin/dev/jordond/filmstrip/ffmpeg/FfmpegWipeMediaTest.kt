package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.RampFixture
import dev.jordond.filmstrip.ffmpeg.support.WrittenFrames
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.ffmpeg.support.assertFramesNear
import dev.jordond.filmstrip.ffmpeg.support.assertWipeFrame
import dev.jordond.filmstrip.ffmpeg.support.edgeAt
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.wipeSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegWipeMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec(videoRate = VideoRate.Fixed(READ_BITRATE)).withFrameRate(FrameRate.of(RATE))
  private val rows = MediaSource.ofPath(RampFixture.Rows.write(CLIP_SIZE, RATE).absolutePath)
  private val columns = MediaSource.ofPath(RampFixture.Columns.write(CLIP_SIZE, RATE).absolutePath)

  private class Written(
    val clips: List<ResolvedClip>,
    val frames: WrittenFrames,
  )

  private suspend fun written(
    composition: Composition,
    vararg sources: MediaSource,
  ): Written {
    val lowered = fixture.plannedLowering(composition, spec, sources.toList())
    val clips =
      lowered.export.composition
        .shouldNotBeNull()
        .tracks
        .first()
        .clips
    val frames = fixture.writtenFrames(fixture.plannedRun(composition, spec))
    withClue("the export keeps the clip size") { frames.size shouldBe CLIP_SIZE }
    return Written(clips, frames)
  }

  private suspend fun plain(source: MediaSource): Yuv420Frame =
    written(compositionOf { clip(source) }, source).frames.frames[PLAIN_SLOT]

  private suspend fun plainColour(colour: ArgbColor): Yuv420Frame {
    val composition =
      compositionOf {
        clip(rows)
        solid(colour, 800.milliseconds)
      }
    return fixture.writtenFrames(fixture.plannedRun(composition, spec)).frames[RATE + PLAIN_SLOT]
  }

  private fun Written.assertAtSlots(
    window: ResolvedTransition,
    from: TransitionEdge,
    earlier: Yuv420Frame,
    later: Yuv420Frame,
  ) {
    val slots = wipeSlotsOf(window, from.extentIn(CLIP_SIZE))
    listOf(slots.even, slots.odd, slots.third).forEach { slot ->
      val edge = edgeAt(window, slot, from.extentIn(CLIP_SIZE))
      assertWipeFrame(frames.frames[slot.toInt()], earlier, later, from, edge, READ_TOLERANCE, "slot $slot")
    }
    withClue("the three slots read three different edges") {
      listOf(slots.even, slots.odd, slots.third)
        .map { edgeAt(window, it, from.extentIn(CLIP_SIZE)) }
        .toSet()
        .size shouldBe 3
    }
  }

  private fun Written.assertOutside(
    window: ResolvedTransition,
    before: Yuv420Frame,
    after: Yuv420Frame,
  ) {
    assertFramesNear(
      frames.frames[window.slots.first.toInt() - 1],
      before,
      READ_TOLERANCE,
      "the slot before the window",
    )
    assertFramesNear(frames.frames[window.slots.last.toInt() + 1], after, READ_TOLERANCE, "the slot after the window")
    assertFramesNear(frames.frames[window.slots.last.toInt()], after, READ_TOLERANCE, "the last slot of the window")
  }

  private suspend fun assertClipWipe(from: TransitionEdge) {
    val composition =
      compositionOf {
        clip(rows)
        clip(columns) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
      }
    val read = written(composition, rows, columns)
    val window = read.clips[1].transitionIn.shouldNotBeNull()
    val outgoing = plain(rows)
    val incoming = plain(columns)

    read.assertAtSlots(window, from, outgoing, incoming)
    read.assertOutside(window, outgoing, incoming)
  }

  @Test
  fun `a clip wipe from the start reads each side of the shared edge`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(TransitionEdge.Start) }

  @Test
  fun `a clip wipe from the top reads each side of the shared edge`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(TransitionEdge.Top) }

  @Test
  fun `a clip wipe from the end reads each side of the shared edge`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(TransitionEdge.End) }

  @Test
  fun `a clip wipe from the bottom reads each side of the shared edge`() =
    runTest(timeout = TIMEOUT) { assertClipWipe(TransitionEdge.Bottom) }

  @Test
  fun `a first clip wipes in over the fill from the edge`() =
    runTest(timeout = TIMEOUT) {
      listOf(TransitionEdge.Top, TransitionEdge.End).forEach { from ->
        val composition =
          compositionOf {
            clip(rows) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
            fill(Fill.Solid(FILL))
          }
        val read = written(composition, rows)
        val window =
          read.clips
            .first()
            .transitionIn
            .shouldNotBeNull()
        val colour = plainColour(FILL)

        read.assertAtSlots(window, from, colour, plain(rows))
      }
    }

  @Test
  fun `a last clip's transition out wipes the fill in from the edge`() =
    runTest(timeout = TIMEOUT) {
      listOf(TransitionEdge.Start, TransitionEdge.Bottom).forEach { from ->
        val composition =
          compositionOf {
            clip(rows) { transitionOut(TransitionKind.Wipe(from), WINDOW) }
            fill(Fill.Solid(FILL))
          }
        val read = written(composition, rows)
        val window =
          read.clips
            .last()
            .transitionOut
            .shouldNotBeNull()
        val clip = plain(rows)
        val colour = plainColour(FILL)

        read.assertAtSlots(window, from, clip, colour)
        assertFramesNear(read.frames.frames[window.slots.first.toInt() - 1], clip, READ_TOLERANCE, "before the tail")
        assertFramesNear(read.frames.frames.last(), colour, READ_TOLERANCE, "the last frame is the colour")
      }
    }

  @Test
  fun `a wipe and a dissolve in one track each draw over their own window`() =
    runTest(timeout = TIMEOUT) {
      val from = TransitionEdge.Start
      val composition =
        compositionOf {
          clip(rows)
          clip(columns) { transitionIn(TransitionKind.Dissolve, WINDOW) }
          clip(rows) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
        }
      val read = written(composition, rows, columns, rows)
      val dissolve = read.clips[1].transitionIn.shouldNotBeNull()
      val wipe = read.clips[2].transitionIn.shouldNotBeNull()
      val first = plain(rows)
      val second = plain(columns)

      read.assertAtSlots(wipe, from, second, first)
      val slot = (dissolve.slots.first + dissolve.slots.last) / 2
      val share = transitionProgressAt(slot, dissolve.slots, dissolve.easing)
      var worst = 0
      for (y in 0 until CLIP_SIZE.height step PROBE_STEP) {
        for (x in 0 until CLIP_SIZE.width step PROBE_STEP) {
          val expected = dissolvedCode(first.luma(x, y), second.luma(x, y), share)
          worst = maxOf(worst, abs(read.frames.frames[slot.toInt()].luma(x, y) - expected))
        }
      }
      withClue(
        "the dissolve slot $slot at $share is a mix of the two clips",
      ) { (worst <= READ_TOLERANCE) shouldBe true }
    }

  private companion object {
    const val RATE = 25
    const val PLAIN_SLOT = 5
    const val PROBE_STEP = 7
    val WINDOW = 480.milliseconds
    val CLIP_SIZE = Size(322, 194)
    val READ_BITRATE = Bitrate.mbps(20)
    const val READ_TOLERANCE = 4
    val FILL = ArgbColor(0xFFFF00FF.toInt())
  }
}
