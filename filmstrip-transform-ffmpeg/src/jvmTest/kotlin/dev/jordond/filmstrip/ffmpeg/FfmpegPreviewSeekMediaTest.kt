package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.ffmpeg.internal.preview.FfmpegPreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegPreviewSeekMediaTest : FfmpegPreviewCase() {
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

      val hidden = firstFrame(overlaid(watermark(opacity = 0f)), PROBE_POSITION)
      val whole = firstFrame(overlaid(watermark(opacity = 1f)), PROBE_POSITION)
      withClue("the overlay changed nothing at the probe") { hidden.contentEquals(whole).shouldBeFalse() }
      withClue("the scrubbed animation drew no overlay at all") { landed.contentEquals(hidden).shouldBeFalse() }
      withClue("the scrubbed animation drew the overlay whole") { landed.contentEquals(whole).shouldBeFalse() }
    }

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

  @Test
  fun `a seek into a fade from the fill reads the weight the export gives that slot`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip()
      try {
        val source = MediaSource.ofPath(grey.absolutePath)
        val fading =
          compositionOf {
            clip(source) { transitionIn(TransitionKind.Dissolve, FADE_LENGTH) }
            fill(Fill.Solid(FILL))
          }
        val colour =
          compositionOf {
            solid(FILL, FADE_LENGTH)
            frame(OutputFrame.Fixed(GREY_SIZE))
          }
        val slots =
          engine
            .resolve(fading, FADE_SPEC)
            .shouldBeInstanceOf<ResolveResult.Resolved>()
            .composition.tracks
            .first()
            .clips
            .first()
            .transitionIn
            .shouldNotBeNull()
            .slots

        val clipRead = rgbAt(fading, slots.last)
        val fillRead = rgbAt(colour, 0)
        assertSeparated(clipRead, fillRead)
        val reads =
          listOf(slots.first + 2, slots.first + 6).map { slot ->
            val seeked = slotFrame(fading, slot, seeked = true)
            withClue("the seek to slot $slot read a different frame than reading forward did") {
              seeked.bytes.contentEquals(slotFrame(fading, slot, seeked = false).bytes).shouldBeTrue()
            }
            val progress = transitionProgressAt(slot, slots, Easing.Linear)
            val expected = mixed(fillRead, clipRead, progress)
            withClue("slot $slot read ${seeked.centre} against $expected at weight $progress") {
              listOf(
                seeked.centre.red - expected.red,
                seeked.centre.green - expected.green,
                seeked.centre.blue - expected.blue,
              ).forEach { (abs(it) <= READ_TOLERANCE).shouldBeTrue() }
            }
            seeked.centre
          }
        withClue("the two slots read the same weight") { (reads.first() == reads.last()).shouldBeFalse() }
      } finally {
        grey.delete()
      }
    }

  private data class Rgb(
    val red: Int,
    val green: Int,
    val blue: Int,
  )

  private class SlotFrame(
    val bytes: ByteArray,
    val centre: Rgb,
  )

  private suspend fun slotFrame(
    composition: Composition,
    slot: Long,
    seeked: Boolean,
  ): SlotFrame {
    val result = engine.openPreview(composition, FADE_SPEC, at = outputSlotTime(if (seeked) slot else 0, FADE_RATE))
    val opened =
      result as? PreviewStreamResult.Opened
        ?: fail("the preview was refused: ${(result as PreviewStreamResult.Refused).error}")
    val stream = opened.stream.shouldBeInstanceOf<FfmpegPreviewStream>()
    return try {
      val frames = if (seeked) 1 else slot.toInt() + 1
      val bytes = withClue("the pump ran out") { List(frames) { stream.next().shouldNotBeNull() }.last() }
      val at = (stream.size.height / 2 * stream.size.width + stream.size.width / 2) * CHANNELS
      SlotFrame(
        bytes,
        Rgb(bytes[at].toInt() and BYTE_MASK, bytes[at + 1].toInt() and BYTE_MASK, bytes[at + 2].toInt() and BYTE_MASK),
      )
    } finally {
      stream.close()
    }
  }

  private suspend fun rgbAt(
    composition: Composition,
    slot: Long,
  ): Rgb = slotFrame(composition, slot, seeked = true).centre

  private fun mixed(
    from: Rgb,
    to: Rgb,
    progress: Double,
  ): Rgb =
    Rgb(
      dissolvedCode(from.red, to.red, progress),
      dissolvedCode(from.green, to.green, progress),
      dissolvedCode(from.blue, to.blue, progress),
    )

  private fun assertSeparated(
    clip: Rgb,
    fill: Rgb,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $clip against $fill") {
      listOf(clip.red - fill.red, clip.green - fill.green, clip.blue - fill.blue).forEach {
        (abs(it) * SLOT_WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * READ_TOLERANCE
      }
    }
  }

  private fun greyClip(): File {
    val target = File.createTempFile("filmstrip-grey", ".mp4")
    val picture = "color=c=0x808080:s=${GREY_SIZE.width}x${GREY_SIZE.height}:r=$FADE_RATE_VALUE:d=1.2,format=yuv420p"
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        picture,
        "-c:v",
        "libx264",
        "-pix_fmt",
        "yuv420p",
        target.absolutePath,
      ).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the grey clip: $log") { process.waitFor() shouldBe 0 }
    return target
  }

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
      tracks = listOf(Track(listOf(Clip(MediaSource.ofPath(landscape.absolutePath))))),
      effects = listOf(overlay),
    )
  }

  private companion object {
    const val ENCODER_LOSS_FLOOR_DB = 59.0

    const val FADE_RATE_VALUE = 25
    val GREY_SIZE = Size(320, 192)
    val FADE_RATE = FrameRate.of(FADE_RATE_VALUE)
    val FADE_SPEC = ExportSpec().withFrameRate(FADE_RATE)
    val FADE_LENGTH = 400.milliseconds
    val FILL = ArgbColor(0xFFFF00FF.toInt())
    const val READ_TOLERANCE = 4
    const val SLOT_WEIGHT_STEP = 0.1
    const val BYTE_MASK = 0xFF

    val SHORT_FADE = 500.milliseconds
    val SETTLED_POSITION = 1.seconds
    const val SETTLED_FRAME = 30
    const val SETTLED_OPACITY = 0.5f

    val WINDOW = TimeRange.of(500.milliseconds, 1_500.milliseconds)
    val BEFORE_WINDOW = 210.milliseconds
    val INSIDE_WINDOW = 810.milliseconds
    val AFTER_WINDOW = 1_610.milliseconds
  }
}
