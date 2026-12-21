package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIRST_BLUE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.GRID_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.QUIET_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.SEAM_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.SECOND_BLUE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.THIRD_BLUE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Shown
import dev.jordond.filmstrip.ffmpeg.support.assertOnTheGrid
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.indexedClip
import dev.jordond.filmstrip.ffmpeg.support.levelAt
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegFrameGridMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `hands a clip trimmed off the frame grid to the next one on it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val first = indexedClip(FrameRate.of(SEAM_RATE), 2.seconds, blue = FIRST_BLUE)
      val second = indexedClip(FrameRate.of(SEAM_RATE), 2.seconds, blue = SECOND_BLUE)

      listOf(1_010.milliseconds, 1_020.milliseconds).forEach { length ->
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(first.absolutePath)) { trim(TimeRange.of(Duration.ZERO, length)) }
            clip(MediaSource.ofPath(second.absolutePath)) { trim(TimeRange.of(Duration.ZERO, 1.seconds)) }
          }
        val output = File.createTempFile("filmstrip-grid-seam", ".mp4").also { it.delete() }
        fixture.exported(fixture.plannedRun(composition, ExportSpec(frameRate = FrameRate.of(SEAM_RATE))), output)

        val frames = writtenFrames(output.absolutePath)
        assertOnTheGrid(
          frames,
          outputSlotOf(length + 1.seconds, FrameRate.of(SEAM_RATE)),
          FrameRate.of(SEAM_RATE),
          "a first clip of $length",
        )
        val seam = outputSlotOf(length, FrameRate.of(SEAM_RATE)).toInt()
        frames[seam - 1].shown shouldBe Shown(FIRST_BLUE, seam - 1)
        frames[seam].shown shouldBe Shown(SECOND_BLUE, 0)

        output.delete()
      }

      first.delete()
      second.delete()
    }

  @Test
  fun `lays back to back clips off the frame grid without drifting`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val blues = listOf(FIRST_BLUE, SECOND_BLUE, THIRD_BLUE)
      val sources = blues.map { indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = it) }
      val composition =
        compositionOf {
          sources.forEach {
            clip(
              MediaSource.ofPath(it.absolutePath),
            ) { trim(TimeRange.of(Duration.ZERO, OFF_GRID_TRIM)) }
          }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(GRID_RATE))
      val laid =
        fixture.plannedTracks(composition, spec, sources.map { MediaSource.ofPath(it.absolutePath) }).single().clips

      val output = File.createTempFile("filmstrip-grid-three", ".mp4").also { it.delete() }
      fixture.exported(fixture.plannedRun(composition, spec), output)

      val frames = writtenFrames(output.absolutePath)
      assertOnTheGrid(
        frames,
        outputSlotOf(OFF_GRID_TRIM * 3, FrameRate.of(GRID_RATE)),
        FrameRate.of(GRID_RATE),
        "three clips of $OFF_GRID_TRIM",
      )
      laid.forEachIndexed { index, clip ->
        val opens = outputSlotOf(clip.span.start, FrameRate.of(GRID_RATE)).toInt()
        frames[opens].shown shouldBe Shown(blues[index], 0)
        if (index > 0) frames[opens - 1].shown?.blue shouldBe blues[index - 1]
      }

      output.delete()
      sources.forEach { it.delete() }
    }

  @Test
  fun `opens every looping pass on the slot its start lands on`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val picture = indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = FIRST_BLUE)
      val pictureSource = MediaSource.ofPath(picture.absolutePath)
      val toneSource = MediaSource.ofPath(fixture.long.absolutePath)
      val composition =
        compositionOf {
          track {
            clip(pictureSource) { trim(LoopingCases.BED_TRIM) }
            looping()
          }
          track(TrackContent.Audio) {
            clip(toneSource) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(GRID_RATE))
      val laid = fixture.plannedTracks(composition, spec, listOf(pictureSource, toneSource)).first().clips
      withClue("the run laid ${laid.size} passes, too few for a pass to drift") { (laid.size > 3).shouldBeTrue() }

      val output = File.createTempFile("filmstrip-grid-loop", ".mp4").also { it.delete() }
      fixture.exported(fixture.plannedRun(composition, spec), output)

      val frames = writtenFrames(output.absolutePath)
      assertOnTheGrid(
        frames,
        outputSlotOf(LoopingCases.PRIMARY_RUN, FrameRate.of(GRID_RATE)),
        FrameRate.of(GRID_RATE),
        "a looping primary",
      )
      val trimOpens = outputSlotOf(LoopingCases.BED_TRIM.start, FrameRate.of(GRID_RATE)).toInt()
      laid.forEachIndexed { pass, clip ->
        val opens = outputSlotOf(clip.span.start, FrameRate.of(GRID_RATE)).toInt()
        withClue("pass ${pass + 1} opening on slot $opens") {
          frames[opens].shown shouldBe Shown(FIRST_BLUE, trimOpens)
          if (pass > 0) frames[opens - 1].shown?.index shouldBe trimOpens + (opens - 1 - previousOpening(laid, pass))
        }
      }

      output.delete()
      picture.delete()
    }

  @Test
  fun `opens a primary that starts half a slot in on the slot after it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val picture = indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = FIRST_BLUE)
      val composition =
        compositionOf {
          track {
            clip(MediaSource.ofPath(picture.absolutePath))
            start(HALF_SLOT_START)
          }
        }

      val output = File.createTempFile("filmstrip-grid-lead", ".mp4").also { it.delete() }
      fixture.exported(fixture.plannedRun(composition, ExportSpec(frameRate = FrameRate.of(GRID_RATE))), output)

      val frames = writtenFrames(output.absolutePath)
      assertOnTheGrid(
        frames,
        outputSlotOf(HALF_SLOT_START + 2.seconds, FrameRate.of(GRID_RATE)),
        FrameRate.of(GRID_RATE),
        "a half slot start",
      )
      val opens = outputSlotOf(HALF_SLOT_START, FrameRate.of(GRID_RATE)).toInt()
      (0 until opens).forEach { slot -> frames[slot].shown shouldBe null }
      frames[opens].shown shouldBe Shown(FIRST_BLUE, 0)

      output.delete()
      picture.delete()
    }

  @Test
  fun `lays no picture for a clip that covers no slot and keeps its sound`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val before = indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = FIRST_BLUE)
      val between = indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = SECOND_BLUE, sound = 2.seconds)
      val after = indexedClip(FrameRate.of(GRID_RATE), 2.seconds, blue = THIRD_BLUE)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(before.absolutePath)) { trim(TimeRange.of(Duration.ZERO, 1.seconds)) }
          clip(MediaSource.ofPath(between.absolutePath)) { trim(TimeRange.of(Duration.ZERO, UNDER_HALF_SLOT)) }
          clip(MediaSource.ofPath(after.absolutePath)) { trim(TimeRange.of(Duration.ZERO, 1.seconds)) }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(GRID_RATE))
      val sources = listOf(before, between, after).map { MediaSource.ofPath(it.absolutePath) }
      val laid = fixture.plannedTracks(composition, spec, sources).single().clips
      withClue("the middle clip covers a slot") {
        outputSlotsOf(laid[1].span, FrameRate.of(GRID_RATE)).isEmpty().shouldBeTrue()
      }

      val output = File.createTempFile("filmstrip-grid-zero", ".mp4").also { it.delete() }
      fixture.exported(fixture.plannedRun(composition, spec), output)

      val frames = writtenFrames(output.absolutePath)
      val end =
        laid
          .last()
          .span.endExclusive
          .shouldNotBeNull()
      assertOnTheGrid(
        frames,
        outputSlotOf(end, FrameRate.of(GRID_RATE)),
        FrameRate.of(GRID_RATE),
        "a clip covering no slot",
      )
      frames.forEach { frame -> frame.shown?.blue shouldNotBe SECOND_BLUE }
      frames[outputSlotOf(laid[2].span.start, FrameRate.of(GRID_RATE)).toInt()].shown shouldBe Shown(THIRD_BLUE, 0)

      val tone = decodedAudio(between.absolutePath).levelAt(1.seconds)
      val samples = decodedAudio(output.absolutePath)
      val inside = laid[1].span.start + UNDER_HALF_SLOT / 2
      withClue("the clip's own tone is missing at $inside") {
        (samples.levelAt(inside) >= tone * CLIPPED_TONE_FLOOR).shouldBeTrue()
      }
      withClue("the silent clip carried sound") {
        (samples.levelAt(QUIET_READING) <= tone * SILENCE_CEILING).shouldBeTrue()
      }

      output.delete()
      listOf(before, between, after).forEach { it.delete() }
    }

  private fun previousOpening(
    laid: List<ResolvedClip>,
    pass: Int,
  ): Int = outputSlotOf(laid[pass - 1].span.start, FrameRate.of(GRID_RATE)).toInt()

  private companion object {
    val OFF_GRID_TRIM = 1_010.milliseconds
    val UNDER_HALF_SLOT = 10.milliseconds
    val HALF_SLOT_START = 20.milliseconds

    const val CLIPPED_TONE_FLOOR = 0.25f
    const val SILENCE_CEILING = 0.05f
  }
}
