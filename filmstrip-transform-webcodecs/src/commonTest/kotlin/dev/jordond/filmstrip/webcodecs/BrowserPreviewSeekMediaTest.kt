package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.heldTail
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Relaxed seeks in the browser preview: each lands on the slot its sync sample plays on, through a trim, a
 * held tail and a speed.
 */
class BrowserPreviewSeekMediaTest : BrowserPreviewCase() {
  // A sync sample on a whole second is a grid slot the preview can draw, and the floor that puts a
  // relaxed seek back on the grid used to land a slot short of it, because a slot at thirty frames
  // a second is not a whole number of microseconds.
  @Test
  fun aRelaxedSeekLandsOnASyncSampleThatSitsOnAWholeSecond() =
    runTest {
      val preview = previewOf(compositionOf(MediaSource.Bytes(secondKeyFrameClip())))

      try {
        val opening = frameTime(FRAME_RATE)
        val seek = preview.syncSampleAt(opening + frameTime(CLIP_PROBE))

        seek shouldBe opening
      } finally {
        preview.release()
      }
    }

  // A trim between two source frames puts the sync sample on the second between two output slots. A
  // relaxed seek lands on the slot the grid puts that sample on, which is the slot that draws it,
  // rather than the one before it, which draws the last frame of the group in front.
  @Test
  fun aRelaxedSeekLandsOnTheSlotTheGridPutsItsSyncSampleOn() =
    runTest {
      val trimmed = Clip(MediaSource.Bytes(secondKeyFrameClip()), trim = TimeRange.from(OFF_FRAME_TRIM))
      val preview = previewOf(Composition(tracks = listOf(Track(listOf(trimmed))), audio = AudioSpec.Remove))

      try {
        val laid =
          preview.resolved.tracks
            .first()
            .clips
            .single()
        val keyAt = laid.span.start + frameTime(FRAME_RATE) - OFF_FRAME_TRIM
        val position = laid.span.start + frameTime(PAST_THE_KEY)

        val seek = preview.syncSampleAt(position)

        seek shouldBe outputSlotTime(outputSlotOf(keyAt, FrameRate.of(FRAME_RATE)), FrameRate.of(FRAME_RATE))
      } finally {
        preview.release()
      }
    }

  // A clip trimmed past its own sync sample decodes from one that belongs in front of its trim. A
  // relaxed seek into it settles on the slot the clip opens on rather than reaching back into the clip
  // before it.
  @Test
  fun aRelaxedSeekIntoAClipTrimmedPastItsSyncSampleStaysInThatClip() =
    runTest {
      val trimmed = Clip(MediaSource.Bytes(secondKeyFrameClip()), trim = TimeRange.from(frameTime(MID_GOP_FRAME)))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(rampClip())), trimmed))),
          audio = AudioSpec.Remove,
        )
      val preview = previewOf(composition)

      try {
        val laid =
          preview.resolved.tracks
            .first()
            .clips
            .last()
        val opens = outputSlotTime(outputSlotOf(laid.span.start, FrameRate.of(FRAME_RATE)), FrameRate.of(FRAME_RATE))
        val inClip = laid.span.start + frameTime(GAP_PROBE)

        val seek = preview.syncSampleAt(inClip)

        withClue("a relaxed seek to $inClip left the clip that opens at $opens") { seek shouldBe opens }
        val landed = withClue("no preview frame at $seek") { preview.frameAt(seek).shouldNotBeNull() }
        withClue(
          "a relaxed seek landed on $seek and drew ${landed.at(0.5, 0.5)} where the clip opens on " +
            "${keyed(MID_GOP_FRAME)}",
        ) {
          landed.at(x = 0.5, y = 0.5).isNear(keyed(MID_GOP_FRAME)) shouldBe true
        }
      } finally {
        preview.release()
      }
    }

  // Every slot of the held tail draws the same held frame, so a relaxed seek into it has nothing to decode and lands on
  // the slot it was asked for. Either side of a slot in the middle, the tail's first slot and the duration are read.
  @Test
  fun aRelaxedSeekIntoTheHeldTailLandsOnItsOwnSlot() =
    runTest {
      val preview = previewOf(heldTailComposition())

      try {
        val tail = preview.resolved.heldTail
        withClue("a bed of $BED_FRAMES frames under a shorter primary left no tail") { tail.isEmpty() shouldBe false }
        val middle = (tail.first + tail.last) / 2
        val third = frameTime(1) / 3

        val roundsDown = outputSlotTime(middle, FrameRate.of(FRAME_RATE)) + third
        val down = preview.syncSampleAt(roundsDown)
        withClue("a relaxed seek to $roundsDown left slot $middle") {
          down shouldBe
            outputSlotTime(middle, FrameRate.of(FRAME_RATE))
        }
        val landed = withClue("no preview frame at $down") { preview.frameAt(down).shouldNotBeNull() }
        landed.presentationTime shouldBe outputSlotTime(middle, FrameRate.of(FRAME_RATE))

        val roundsUp = outputSlotTime(middle, FrameRate.of(FRAME_RATE)) - third
        withClue("the probe at $roundsUp is not on slot $middle") {
          outputSlotOf(roundsUp, FrameRate.of(FRAME_RATE)) shouldBe
            middle
        }
        val up = preview.syncSampleAt(roundsUp)
        withClue("a relaxed seek to $roundsUp moved forward to $up") { (up <= roundsUp) shouldBe true }
        withClue("a relaxed seek to $roundsUp left slot $middle") {
          outputSlotOf(up, FrameRate.of(FRAME_RATE)) shouldBe
            middle
        }

        val opening = outputSlotTime(tail.first, FrameRate.of(FRAME_RATE))
        withClue("a relaxed seek to the tail's first slot moved") { preview.syncSampleAt(opening) shouldBe opening }

        val end = preview.syncSampleAt(preview.resolved.duration)
        withClue("a relaxed seek to the duration left the tail") {
          end shouldBe
            outputSlotTime(tail.last, FrameRate.of(FRAME_RATE))
        }
      } finally {
        preview.release()
      }
    }

  // The primary's last covered slot is a decoded frame like any other, so a relaxed seek there still goes back to the
  // sync sample the ramp opens on, however long the tail after it runs.
  @Test
  fun aRelaxedSeekToThePrimarysLastCoveredSlotLandsOnItsSyncSample() =
    runTest {
      val preview = previewOf(heldTailComposition())

      try {
        val tail = preview.resolved.heldTail
        withClue("a bed of $BED_FRAMES frames under a shorter primary left no tail") { tail.isEmpty() shouldBe false }
        val laid =
          preview.resolved.tracks
            .first()
            .clips
            .single()
        val opens = outputSlotTime(outputSlotOf(laid.span.start, FrameRate.of(FRAME_RATE)), FrameRate.of(FRAME_RATE))
        val lastCovered = outputSlotTime(tail.first - 1, FrameRate.of(FRAME_RATE))

        withClue("a relaxed seek to $lastCovered missed the sync sample") {
          preview.syncSampleAt(lastCovered) shouldBe opens
        }
      } finally {
        preview.release()
      }
    }

  // The sync sample sits a second into the source, which at a speed lands somewhere other than a second in.
  @Test
  fun aRelaxedSeekAtASpeedLandsWhereTheSyncSamplePlays() =
    runTest {
      val source = MediaSource.Bytes(secondKeyFrameClip())
      val speed = 1.2
      val composition =
        Composition(tracks = listOf(Track(listOf(Clip(source, speed = speed)))), audio = AudioSpec.Remove)
      val preview = previewOf(composition)

      try {
        val clip =
          preview.resolved.tracks
            .first()
            .clips
            .first()
        val landing = outputLengthOf(1.seconds, speed)
        val past = clip.outputDuration - frameTime(1)

        val seek = preview.syncSampleAt(past)

        seek shouldBe outputSlotTime(outputSlotOf(landing, FrameRate.of(FRAME_RATE)), FrameRate.of(FRAME_RATE))
      } finally {
        preview.release()
      }
    }

  /**
   * A clip long enough to carry the sync sample the fixtures write every second, painted in a step
   * of its own so a frame past that second is still a color a channel can hold.
   */
  private suspend fun secondKeyFrameClip(): ByteArray =
    makeClip(
      width = WIDTH,
      height = HEIGHT,
      frames = KEY_FRAME_FRAMES,
      frameRate = FrameRate.of(FRAME_RATE),
    ) { index, _ ->
      keyed(index)
    }

  private companion object {
    // Half a second past the sync sample the fixtures write on the second, so a seek has somewhere
    // to come back from.
    const val KEY_FRAME_FRAMES = 45

    // Half way between the two sync samples that clip carries.
    const val MID_GOP_FRAME = 15

    // Between that clip's frames at fifteen and sixteen, so its sync sample on the second lands
    // between two output slots once the trim is taken off, and a slot a little past that sample.
    val OFF_FRAME_TRIM = 510.milliseconds
    const val PAST_THE_KEY = 18

    fun keyed(index: Int): Rgb = Rgb(RAMP_BASE + index, RAMP_BASE + index, MAX_CHANNEL - index)
  }
}
