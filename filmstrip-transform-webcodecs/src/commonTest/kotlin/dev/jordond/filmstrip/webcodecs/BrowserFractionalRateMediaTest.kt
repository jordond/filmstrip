package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit

class BrowserFractionalRateMediaTest : BrowserPreviewCase() {
  @Test
  fun aWholeRateClipExportedAtAnNtscRateShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      val source = indexedClip(FIRST_GREEN)
      listOf(FrameRate.ntsc(30), FrameRate.ntsc(24)).forEach { rate ->
        assertNearestOnEverySlot(
          "one clip at ${rate.numerator}/${rate.denominator}",
          compositionOf { clip(source) },
          listOf(source),
          rate,
        )
      }
    }

  @Test
  fun aCutBetweenTwoNtscSlotsHandsOverOnTheSlotTheGridPicks() =
    runTest(timeout = TIMEOUT) {
      val first = indexedClip(FIRST_GREEN)
      val second = indexedClip(SECOND_GREEN)
      val composition =
        compositionOf {
          clip(first) { trim(TimeRange.of(Duration.ZERO, BETWEEN_SLOTS)) }
          clip(second) { trim(TimeRange.of(Duration.ZERO, SECOND_LENGTH)) }
        }
      assertNearestOnEverySlot("a cut at $BETWEEN_SLOTS", composition, listOf(first, second), FrameRate.ntsc(30))
    }

  @Test
  fun aClipAtTwiceItsSpeedAtAnNtscRateShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      val source = indexedClip(FIRST_GREEN)
      val composition = compositionOf { clip(source) { speed(2.0) } }
      assertNearestOnEverySlot("a clip at 2x", composition, listOf(source), FrameRate.ntsc(24))
    }

  @Test
  fun anNtscSourceProbesAtItsOwnRate() =
    runTest(timeout = TIMEOUT) {
      val info = BrowserProber().probe(NTSC).shouldBeInstanceOf<ProbeResult.Success>().info

      info.video.shouldNotBeNull().frameRate shouldBe NtscClip.RATE
    }

  @Test
  fun anNtscSourceExportsOnItsOwnGrid() =
    runTest(timeout = TIMEOUT) {
      val composition = compositionOf { clip(NTSC) }
      val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, heightPx = NTSC_HALF_HEIGHT)
      val plan = planOf(webCodecsFilmstrip(), composition, spec)
      plan.path shouldBe ExportPath.Transcode
      plan.output.frameRate shouldBe NtscClip.RATE

      val output = outputOf(exportOf(composition, MediaSink.Uri(""), spec))
      val written = BrowserProber().probe(output).shouldBeInstanceOf<ProbeResult.Success>().info
      written.video.shouldNotBeNull().frameRate shouldBe NtscClip.RATE

      val frames = decodeFrames(output)
      val slots = outputSlotsOf(TimeRange.of(Duration.ZERO, NtscClip.DURATION), NtscClip.RATE).toList()
      withClue("frames in the file") { frames.size shouldBe slots.size }
      frames.zip(slots).forEach { (frame, slot) ->
        val slotUs = outputSlotTime(slot, NtscClip.RATE).toDouble(DurationUnit.MICROSECONDS)
        withClue("slot $slot of the file sits at ${frame.timestampUs} us for $slotUs us") {
          (abs(frame.timestampUs - slotUs) <= TICK_US) shouldBe true
        }
      }
    }

  private suspend fun assertNearestOnEverySlot(
    what: String,
    composition: Composition,
    sources: List<MediaSource.Bytes>,
    rate: FrameRate,
  ) {
    val decoded = sources.associateWith { decodeFrames(it) }
    val palette =
      decoded.flatMap { (source, frames) ->
        frames.indices.map { Shown(source, it) to frames[it].center() }
      }
    val resolved = resolve(composition, rate)
    val expected =
      resolved.tracks
        .single()
        .clips
        .flatMap { clip ->
          val times = decoded.getValue(clip.source as MediaSource.Bytes).map { it.timestampUs.microseconds }
          outputSlotsOf(clip.span, rate).map { slot ->
            val target = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)
            slot to Shown(clip.source, nearestSourceFrame(times, target).shouldNotBeNull())
          }
        }.sortedBy { it.first }
        .map { it.second }

    val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, frameRate = rate)
    val written = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), spec)))
    withClue("$what, frames in the file") { written.size shouldBe expected.size }
    written.forEachIndexed { slot, frame ->
      val slotUs = outputSlotTime(slot.toLong(), rate).toDouble(DurationUnit.MICROSECONDS)
      withClue("$what, slot $slot of the file sits at ${frame.timestampUs} us for $slotUs us") {
        (abs(frame.timestampUs - slotUs) <= TICK_US) shouldBe true
      }
      withClue("$what, slot $slot of the file") { palette.nearest(frame.center()) shouldBe expected[slot] }
    }

    val preview = resolved.toBrowserPreview(composition)
    try {
      expected.forEachIndexed { slot, shown ->
        val at = outputSlotTime(slot.toLong(), rate)
        val frame = withClue("$what, no preview frame at slot $slot") { preview.frameAt(at).shouldNotBeNull() }
        withClue("$what, slot $slot of the preview") {
          frame.presentationTime shouldBe at
          palette.nearest(frame.at(x = 0.5, y = 0.5)) shouldBe shown
        }
      }
    } finally {
      preview.release()
    }
  }

  private suspend fun indexedClip(green: Int): MediaSource.Bytes =
    MediaSource.ofOwnedBytes(
      makeClip(width = WIDTH, height = HEIGHT, frames = INDEXED_FRAMES, frameRate = FrameRate.of(FRAME_RATE)) { k, _ ->
        Rgb(CHANNEL_BASE + k % RED_LEVELS * RED_STEP, green, CHANNEL_BASE + k / RED_LEVELS * BLUE_STEP)
      },
    )

  private fun OutputFrame.center(): Rgb = at(x = 0.5, y = 0.5)

  private fun List<Pair<Shown, Rgb>>.nearest(color: Rgb): Shown =
    minBy { (_, known) ->
      abs(known.red - color.red) + abs(known.green - color.green) + abs(known.blue - color.blue)
    }.first

  private data class Shown(
    val source: MediaSource,
    val frame: Int,
  ) {
    override fun toString(): String = "frame $frame of clip ${source.hashCode()}"
  }

  private companion object {
    val TIMEOUT = 2.minutes
    const val INDEXED_FRAMES = 45
    const val CHANNEL_BASE = 30
    const val RED_LEVELS = 6
    const val RED_STEP = 40
    const val BLUE_STEP = 28
    const val FIRST_GREEN = 40
    const val SECOND_GREEN = 200
    const val TICK_US = 1.0
    const val NTSC_HALF_HEIGHT = 120
    val NTSC = MediaSource.Uri("/base/kotlin/${NtscClip.FILE_NAME}")

    val BETWEEN_SLOTS = 1_010.milliseconds
    val SECOND_LENGTH = 1_000.milliseconds
  }
}
