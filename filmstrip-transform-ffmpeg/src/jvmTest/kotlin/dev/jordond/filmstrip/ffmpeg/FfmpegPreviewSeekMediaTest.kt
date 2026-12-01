package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A preview opened part way in: the frame a seek lands on, and what an overlay or a ramp draws there,
 * against what the export writes.
 */
class FfmpegPreviewSeekMediaTest : FfmpegPreviewCase() {
  // Reading forward from the head and seeking straight there have to reach the same frame, or the
  // seek is landing on a different part of the clip than playback would.
  @Test
  fun `an input seek lands on the frame reading forward reaches`() =
    runTest(timeout = TIMEOUT) {
      val composition = graded()

      val read = open(composition, Duration.ZERO)
      val forward =
        try {
          repeat(PROBE_FRAME) {
            withClue("the pump ran out before frame $PROBE_FRAME") {
              read.next().shouldNotBeNull()
            }
          }
          withClue("the pump ran out before frame $PROBE_FRAME") { read.next().shouldNotBeNull() }
        } finally {
          read.close()
        }

      val seeked = open(composition, PROBE_POSITION)
      val landed =
        try {
          withClue("the seeked pump delivered no frame") { seeked.next().shouldNotBeNull() }
        } finally {
          seeked.close()
        }

      seeked.startPosition shouldBe PROBE_POSITION
      withClue("the seek landed on a different frame than reading forward did") {
        forward.contentEquals(landed).shouldBeTrue()
      }
    }

  // An overlay image cannot be seeked into, so its branch is carried to the scrub instead. Without
  // that the animation restarts wherever the seek lands and the overlay is drawn at its opening
  // value. The probe is a fifth of the way into the fade, because both ends of a ramp read the same
  // under a restarted animation as under a carried one.
  @Test
  fun `a seek into an overlay animation draws what the export draws`() =
    runTest(timeout = TIMEOUT) {
      val faded = overlaid(watermark(animation = fade(inDuration = FIXTURE_LENGTH)))

      val read = open(faded, Duration.ZERO)
      val forward =
        try {
          repeat(PROBE_FRAME) {
            withClue("the pump ran out before frame $PROBE_FRAME") {
              read.next().shouldNotBeNull()
            }
          }
          withClue("the pump ran out before frame $PROBE_FRAME") { read.next().shouldNotBeNull() }
        } finally {
          read.close()
        }

      val landed = firstFrame(faded, PROBE_POSITION)
      withClue("the scrubbed animation drew a different frame than playback did") {
        forward.contentEquals(landed).shouldBeTrue()
      }

      // Both ends of the same fade, scrubbed to the same frame of the same clip, so the overlay is
      // all that differs between them. A fifth of the way up the ramp is neither.
      val hidden = firstFrame(overlaid(watermark(opacity = 0f)), PROBE_POSITION)
      val whole = firstFrame(overlaid(watermark(opacity = 1f)), PROBE_POSITION)
      withClue("the overlay changed nothing at the probe") { hidden.contentEquals(whole).shouldBeFalse() }
      withClue("the scrubbed animation drew no overlay at all") { landed.contentEquals(hidden).shouldBeFalse() }
      withClue("the scrubbed animation drew the overlay whole") { landed.contentEquals(whole).shouldBeFalse() }
    }

  // Past the ramp the fade holds the authored opacity, which a resting mixer applies on the frames the geq is switched
  // off on. Both switch on the frame's own time, so a scrub landing past the ramp has to turn the mixer on there. The
  // settled opacity is below full strength, so a scrub that left the mixer off would draw the overlay whole.
  @Test
  fun `a seek past the end of a ramp draws the value it settled on`() =
    runTest(timeout = TIMEOUT) {
      val settled = overlaid(watermark(opacity = SETTLED_OPACITY, animation = fade(inDuration = SHORT_FADE)))

      val read = open(settled, Duration.ZERO)
      val forward =
        try {
          repeat(SETTLED_FRAME) {
            withClue("the pump ran out before frame $SETTLED_FRAME") {
              read.next().shouldNotBeNull()
            }
          }
          withClue("the pump ran out before frame $SETTLED_FRAME") { read.next().shouldNotBeNull() }
        } finally {
          read.close()
        }

      val landed = firstFrame(settled, SETTLED_POSITION)
      val whole = firstFrame(overlaid(watermark()), SETTLED_POSITION)

      withClue("the settled overlay was drawn differently than playback drew it") {
        forward.contentEquals(landed).shouldBeTrue()
      }
      withClue("the settled overlay was drawn whole, with its resting mixer off") {
        landed.contentEquals(whole).shouldBeFalse()
      }
    }

  // A scrub inside a frame period opens on the output slot it lands on, the clip and the overlay's
  // branch both, so the frame it hands over is the one reading forward reaches on that slot. Every
  // other probe here sits on the grid, where every reading of a scrub agrees anyway.
  @Test
  fun `a seek inside a frame period carries the branch onto the frame it lands on`() =
    runTest(timeout = TIMEOUT) {
      val faded = overlaid(watermark(animation = fade(inDuration = OFF_GRID_FADE)))
      val slot = outputSlotOf(OFF_GRID_POSITION, FrameRate.of(FIXTURE_RATE))

      val read = open(faded, Duration.ZERO)
      val forward =
        try {
          repeat(slot.toInt()) { withClue("the pump ran out before slot $slot") { read.next().shouldNotBeNull() } }
          withClue("the pump ran out before slot $slot") { read.next().shouldNotBeNull() }
        } finally {
          read.close()
        }

      val seeked = open(faded, OFF_GRID_POSITION)
      val landed =
        try {
          withClue("the seeked pump delivered no frame") { seeked.next().shouldNotBeNull() }
        } finally {
          seeked.close()
        }

      seeked.startPosition shouldBe outputSlotTime(slot, FrameRate.of(FIXTURE_RATE))
      withClue("the branch was read a frame off the one the clip delivered") {
        forward.contentEquals(landed).shouldBeTrue()
      }
    }

  // The window rides the overlay's own branch, which the scrub carries to the seek, so a frame
  // reached by seeking is drawn the way the same frame is when it is read forward. All three probes
  // land inside a frame period, where the pump opens on the slot each one lands on.
  @Test
  fun `a scrubbed preview opens an overlay's window on time`() =
    runTest(timeout = TIMEOUT) {
      val windowed = overlaid(watermark(visibleDuring = WINDOW))

      val early = firstFrame(windowed, BEFORE_WINDOW)
      val open = firstFrame(windowed, INSIDE_WINDOW)
      val shut = firstFrame(windowed, AFTER_WINDOW)

      withClue("the window was open before its start") {
        early.contentEquals(forwardFrame(windowed, BEFORE_WINDOW)).shouldBeTrue()
      }
      withClue("the window was shut at the scrub") {
        open.contentEquals(forwardFrame(windowed, INSIDE_WINDOW)).shouldBeTrue()
      }
      withClue("the window was open past its own end") {
        shut.contentEquals(forwardFrame(windowed, AFTER_WINDOW)).shouldBeTrue()
      }

      // The overlay is all the two references differ by, read at the same scrub, so a probe that
      // matched both would say nothing about the window.
      val always = overlaid(watermark())
      val hidden = overlaid(watermark(opacity = 0f))
      withClue("the overlay was drawn at some other value") {
        open.contentEquals(firstFrame(always, INSIDE_WINDOW)).shouldBeTrue()
      }
      withClue("the overlay changed nothing at the probe") {
        open.contentEquals(firstFrame(hidden, INSIDE_WINDOW)).shouldBeFalse()
      }
      withClue("the overlay was drawn before the window") {
        assertShownAsExported(windowed, BEFORE_WINDOW, early)
        early.contentEquals(firstFrame(always, BEFORE_WINDOW)).shouldBeFalse()
      }
      withClue("the overlay was still drawn past the window") {
        assertShownAsExported(windowed, AFTER_WINDOW, shut)
        shut.contentEquals(firstFrame(always, AFTER_WINDOW)).shouldBeFalse()
      }
    }

  // An export's overlay runs on every frame, shut or open, so a preview reads against that export rather than against a
  // plan holding no overlay at all.
  private suspend fun assertShownAsExported(
    composition: Composition,
    at: Duration,
    shown: ByteArray,
  ) {
    val slot = outputSlotOf(at, FrameRate.of(FIXTURE_RATE)).toInt()
    val written = filterFrames.exportedFrame(composition, slot, ExportSpec(videoRate = VideoRate.Fixed(HIGH_BITRATE)))

    compareFrames(TestFrame(written, FIXTURE_FRAME), TestFrame(shown, FIXTURE_FRAME)).psnrDb shouldBeGreaterThanOrEqual
      ENCODER_LOSS_FLOOR_DB
  }

  private fun overlaid(overlay: ImageOverlay): Composition {
    withClue("the fixture ${landscape.absolutePath} was not downloaded") { landscape.isFile.shouldBeTrue() }
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.of(landscape.absolutePath))))),
      effects = listOf(overlay),
    )
  }

  private companion object {
    // 200 Mbps at this size reads 59.8 dB on both ffmpeg builds.
    const val ENCODER_LOSS_FLOOR_DB = 59.0

    // A fade that is over well before the probe, and an authored opacity it settles on below full strength.
    val SHORT_FADE = 500.milliseconds
    val SETTLED_POSITION = 1.seconds
    const val SETTLED_FRAME = 30
    const val SETTLED_OPACITY = 0.5f

    // A window in the middle of the fixture, with a scrub landing short of it, one well inside it
    // and one well past it. Every scrub sits a third of the way into a frame period, so the pump
    // opens on the slot it sits in and the overlay's branch has to be carried onto that slot too.
    val WINDOW = TimeRange.of(500.milliseconds, 1_500.milliseconds)
    val BEFORE_WINDOW = 210.milliseconds
    val INSIDE_WINDOW = 810.milliseconds
    val AFTER_WINDOW = 1_610.milliseconds
  }
}
