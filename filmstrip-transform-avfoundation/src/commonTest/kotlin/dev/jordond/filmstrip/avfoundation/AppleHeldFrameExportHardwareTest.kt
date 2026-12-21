package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TICK
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.geometry.scale
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoColorPrimaries_SMPTE_C
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_601_4
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleHeldFrameExportHardwareTest : AppleExportCase() {
  @Test
  fun `holds a looping clip's last frame when a pass runs past its end`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val offGrid = TestScratch.directory + "filmstrip-apple-off-grid-clip.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(offGrid, FrameRate.of(OFF_GRID_RATE), OFF_GRID_FRAMES, OFF_GRID_END)
      }

      val composition =
        compositionOf {
          track {
            clip(MediaSource.ofPath(offGrid))
            looping()
          }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(long)) { trim(TimeRange.of(Duration.ZERO, OFF_GRID_RUN)) }
          }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(OFF_GRID_RATE))
      val resolved = resolved(composition, spec)
      val laid = resolved.tracks.single { it.content != TrackContent.Audio }.clips

      val output = temporaryPath("off-grid-loop")
      assertRunsFor(loopExported(composition, spec, output), resolved.duration)

      assertOnTheGrid(sampleTimesOf(output), resolved.duration, FrameRate.of(OFF_GRID_RATE), "a looping clip")
      val first = outputSlotsOf(laid[0].span, FrameRate.of(OFF_GRID_RATE))
      val held = outputSlotTime(first.last, FrameRate.of(OFF_GRID_RATE))
      val clipEnds = outputSlotTime(first.first, FrameRate.of(OFF_GRID_RATE)) + OFF_GRID_END
      val pastTheEnd = clipEnds + (outputSlotTime(first.last + 1, FrameRate.of(OFF_GRID_RATE)) - clipEnds) / 2
      val reopened =
        outputSlotTime(outputSlotsOf(laid[1].span, FrameRate.of(OFF_GRID_RATE)).first, FrameRate.of(OFF_GRID_RATE))
      frameIndexOf(frameOf(output, held)) shouldBe OFF_GRID_FRAMES - 1
      frameIndexOf(frameOf(output, pastTheEnd)) shouldBe OFF_GRID_FRAMES - 1
      frameIndexOf(frameOf(output, reopened)) shouldBe 0

      remove(output)
      remove(offGrid)
    }

  @Test
  fun `holds a clip's last frame over a whole slot when its sound outlasts its picture`() =
    runTest(timeout = TIMEOUT) {
      val offGrid = TestScratch.directory + "filmstrip-apple-short-picture.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(offGrid, FrameRate.of(OFF_GRID_RATE), SHORT_FRAMES, SHORT_PICTURE, audioUntil = SHORT_SOUND)
      }

      val composition =
        compositionOf {
          track {
            clip(MediaSource.ofPath(offGrid))
            clip(MediaSource.ofPath(offGrid))
            start(SHORT_START)
          }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(OFF_GRID_RATE))
      val resolved = resolved(composition, spec)
      val laid = resolved.tracks.single().clips

      val output = temporaryPath("short-picture")
      filmstrip.exportOrFail(composition, spec, output)

      val first = outputSlotsOf(laid[0].span, FrameRate.of(OFF_GRID_RATE))
      val opens = outputSlotTime(first.first, FrameRate.of(OFF_GRID_RATE))
      val lastFrame = opens + SHORT_PICTURE * (SHORT_FRAMES - 1) / SHORT_FRAMES
      val pictureEnds = opens + SHORT_PICTURE
      val passEnds = outputSlotTime(first.last + 1, FrameRate.of(OFF_GRID_RATE))
      val pastThePicture = pictureEnds + (passEnds - pictureEnds) / 2
      val lateInTheTail = passEnds - (passEnds - pictureEnds) / 8

      val times = sampleTimesOf(output)
      times.forEach { time ->
        val slot = outputSlotTime(outputSlotOf(time, FrameRate.of(OFF_GRID_RATE)), FrameRate.of(OFF_GRID_RATE))
        withClue("a frame was written at $time, off the grid: $times") {
          ((time - slot).absoluteValue <= SLOT_ROUNDING).shouldBeTrue()
        }
      }
      val written = times.map { outputSlotOf(it, FrameRate.of(OFF_GRID_RATE)) }
      written shouldBe written.distinct().sorted()
      val shown =
        (0 until outputSlotOf(resolved.duration, FrameRate.of(OFF_GRID_RATE))).filterNot { slot ->
          slot in first && outputSlotTime(slot, FrameRate.of(OFF_GRID_RATE)) >= pictureEnds
        }
      withClue("every slot inside a picture carries its own frame: $times") {
        written.containsAll(shown).shouldBeTrue()
      }

      listOf(lastFrame, pictureEnds, pastThePicture, lateInTheTail).forEach { at ->
        withClue("the frame at $at") { frameIndexOf(frameOf(output, at)) shouldBe SHORT_FRAMES - 1 }
      }
      val second =
        outputSlotTime(outputSlotsOf(laid[1].span, FrameRate.of(OFF_GRID_RATE)).first, FrameRate.of(OFF_GRID_RATE))
      frameIndexOf(frameOf(output, second)) shouldBe 0

      val lowered = resolved.toAvComposition()
      listOf(pastThePicture, lateInTheTail).forEach { at ->
        val thumbnail = frameOf(lowered.composition, lowered.videoComposition, at)
        withClue("the thumbnail at $at") { frameIndexOf(thumbnail) shouldBe SHORT_FRAMES - 1 }
      }

      remove(output)
      remove(offGrid)
    }

  @Test
  fun `holds the primary's last frame to the end under a longer audio track`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val offGrid = TestScratch.directory + "filmstrip-apple-held-tail.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(offGrid, FrameRate.of(OFF_GRID_RATE), OFF_GRID_FRAMES, OFF_GRID_END)
      }
      val badge =
        ImageOverlay(
          ImageSource.ofPath(photoFile()),
          Corner.TopStart,
          scale = BADGE_SCALE,
          animation = fade(inDuration = BADGE_FADE),
        )

      listOf(HELD_RUN, HELD_RUN_PAST_SLOT).forEach { run ->
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(offGrid)) { effects(listOf(badge)) }
            track(TrackContent.Audio) {
              clip(MediaSource.ofPath(long)) { trim(TimeRange.of(Duration.ZERO, run)) }
            }
          }
        val spec = ExportSpec(frameRate = FrameRate.of(OFF_GRID_RATE))
        val resolved = resolved(composition, spec)
        val tail = resolved.heldTail
        withClue("under a $run bed the tail holds only $tail, not seconds of it") {
          (tail.count() > OFF_GRID_RATE).shouldBeTrue()
        }

        val output = temporaryPath("held-tail")
        filmstrip.exportOrFail(composition, spec, output)

        val times = sampleTimesOf(output)
        withClue("under a $run bed") { times.size.toLong() shouldBe resolved.videoSlots }
        assertOnTheGrid(times, resolved.duration, FrameRate.of(OFF_GRID_RATE), "a primary held under a $run bed")
        assertTrackEndsAt(output, AVMediaTypeVideo, outputSlotTime(resolved.videoSlots, FrameRate.of(OFF_GRID_RATE)))
        assertTrackEndsAt(output, AVMediaTypeAudio, resolved.duration)

        val lastCovered = outputSlotTime(tail.first - 1, FrameRate.of(OFF_GRID_RATE))
        val held =
          listOf(tail.first, (tail.first + tail.last) / 2, tail.last).map {
            outputSlotTime(it, FrameRate.of(OFF_GRID_RATE))
          }
        val covered = frameOf(output, lastCovered)
        frameIndexOf(covered) shouldBe OFF_GRID_FRAMES - 1
        val shown = covered.average(BADGE_X, BADGE_Y)
        withClue("the badge at $lastCovered reads $shown, the same as the frame under it") {
          (distance(shown, covered.average(HALF, HALF)) > BADGE_VISIBLE).shouldBeTrue()
        }
        held.forEach { at ->
          val frame = frameOf(output, at)
          withClue("the frame at $at under a $run bed") { frameIndexOf(frame) shouldBe OFF_GRID_FRAMES - 1 }
          withClue(
            "the badge at $at reads ${frame.average(BADGE_X, BADGE_Y)} against $shown on the last covered slot",
          ) {
            (distance(frame.average(BADGE_X, BADGE_Y), shown) <= BADGE_HELD).shouldBeTrue()
          }
        }

        val lowered = resolved.toAvComposition()
        val thumbnail = frameOf(lowered.composition, lowered.videoComposition, held[1])
        withClue("the thumbnail at ${held[1]}") { frameIndexOf(thumbnail) shouldBe OFF_GRID_FRAMES - 1 }

        remove(output)
      }
      remove(offGrid)
    }

  @Test
  fun `stops on the last slot when sound outlasts an sd clip by under half a slot`() =
    runTest(timeout = TIMEOUT) {
      val sd = temporaryPath("sd-under-half-slot-source")
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          sd,
          SD_CLIP_FRAMES,
          AVVideoColorPrimaries_SMPTE_C.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_601_4.orEmpty(),
        )
      }
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(sd))
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(fixture("apple_export_long.mp4"))) { trim(TimeRange.of(Duration.ZERO, SD_BED_RUN)) }
          }
        }
      val spec = ExportSpec(frameRate = FrameRate.of(SD_RATE))
      val resolved = resolved(composition, spec)
      withContext(Dispatchers.Default) { resolved.toAvComposition() }.drawnByCompositor.shouldBeTrue()
      withClue("the audio has to outlast the last slot for this to tell") {
        (resolved.duration > outputSlotTime(resolved.videoSlots, FrameRate.of(SD_RATE))).shouldBeTrue()
      }

      val output = temporaryPath("sd-under-half-slot")
      filmstrip.exportOrFail(composition, spec, output)

      sampleTimesOf(output).size.toLong() shouldBe resolved.videoSlots
      assertTrackEndsAt(output, AVMediaTypeVideo, outputSlotTime(resolved.videoSlots, FrameRate.of(SD_RATE)))
      assertTrackEndsAt(output, AVMediaTypeAudio, resolved.duration)

      remove(output)
      remove(sd)
    }

  private fun assertTrackEndsAt(
    path: String,
    mediaType: String?,
    end: Duration,
  ) {
    val track =
      AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        .tracksWithMediaType(mediaType)
        .single() as AVAssetTrack
    val ends = CMTimeRangeGetEnd(track.timeRange).toDuration()
    withClue("the $mediaType track ends at $ends, not at $end") {
      ((ends - end).absoluteValue <= MEDIA_TICK).shouldBeTrue()
    }
  }

  private companion object {
    val SD_BED_RUN = 1_011.milliseconds

    val HELD_RUN = 5.seconds
    val HELD_RUN_PAST_SLOT = 5_012.milliseconds

    const val BADGE_SCALE = 0.4f
    val BADGE_FADE = 4.seconds
    const val BADGE_X = 0.24f
    const val BADGE_Y = 0.15f

    const val BADGE_VISIBLE = 24
    const val BADGE_HELD = 9
  }
}
