package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TICK
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.copy.CopyPrefix
import dev.jordond.filmstrip.transform.internal.copy.copyPrefixOf
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleFrameGridExportHardwareTest : AppleExportCase() {
  @Test
  fun `hands a clip trimmed off the frame grid to the next one on it`() =
    runTest(timeout = TIMEOUT) {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")

      listOf(1_010.milliseconds, 1_020.milliseconds).forEach { length ->
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(first)) { trim(Duration.ZERO, length) }
            clip(MediaSource.ofPath(second)) { trim(Duration.ZERO, 1.seconds) }
          }

        val output = temporaryPath("off-grid-seam")
        filmstrip.exportOrFail(composition, ExportSpec(frameRate = FrameRate.of(FIXTURE_RATE), heightPx = 240), output)

        assertOnTheGrid(
          sampleTimesOf(output),
          length + 1.seconds,
          FrameRate.of(FIXTURE_RATE),
          "a first clip of $length",
        )
        val seam = outputSlotOf(length, FrameRate.of(FIXTURE_RATE))
        val closing = outputSlotTime(seam - 1, FrameRate.of(FIXTURE_RATE))
        val opening = outputSlotTime(seam, FrameRate.of(FIXTURE_RATE))
        val fromFirst = frameOf(first, closing)
        val fromSecond = frameOf(second)
        assertShows(frameOf(output, closing), fromFirst, fromSecond, "the first clip's last slot at $closing")
        assertShows(frameOf(output, opening), fromSecond, fromFirst, "the second clip's first slot at $opening")

        remove(output)
      }
    }

  @Test
  fun `opens a primary that starts inside a slot on the slot its start rounds to`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val picture = spreadOf(frameOf(landscape))

      listOf(17.milliseconds, 16.milliseconds).forEach { start ->
        val composition =
          compositionOf {
            track {
              clip(MediaSource.ofPath(landscape)) { trim(Duration.ZERO, 2.seconds) }
              start(start)
            }
          }

        val output = temporaryPath("off-grid-start")
        filmstrip.exportOrFail(composition, ExportSpec(frameRate = FrameRate.of(FIXTURE_RATE), heightPx = 240), output)

        assertOnTheGrid(
          sampleTimesOf(output),
          start + 2.seconds,
          FrameRate.of(FIXTURE_RATE),
          "a primary starting at $start",
        )
        val opening = outputSlotOf(start, FrameRate.of(FIXTURE_RATE))
        (0L..opening).forEach { slot ->
          val at = outputSlotTime(slot, FrameRate.of(FIXTURE_RATE))
          val spread = spreadOf(frameOf(output, at))
          val carriesPicture = spread >= picture * PICTURE_SPREAD_FLOOR
          withClue(
            "a primary starting at $start opens on slot $opening, and the frame at $at spans $spread against $picture",
          ) {
            carriesPicture shouldBe (slot == opening)
          }
        }

        remove(output)
      }
    }

  @Test
  fun `copies a clip trimmed off the frame grid up to the grid`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition = compositionOf { clip(MediaSource.ofPath(landscape)) { trim(Duration.ZERO, COPY_TRIM_END) } }
      filmstrip
        .plan(composition, ExportSpec())
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.path shouldBe ExportPath.Copy
      val resolved = resolved(composition, ExportSpec())
      val gridEnd = outputSlotTime(resolved.videoSlots, resolved.output.frameRate)
      withClue("the grid was meant to end before the trim") { (gridEnd < COPY_TRIM_END).shouldBeTrue() }
      val packets =
        readerPacketsOf(
          AVURLAsset(uRL = NSURL.fileURLWithPath(landscape), options = null)
            .tracksWithMediaType(AVMediaTypeVideo)
            .single() as AVAssetTrack,
        )

      val output = temporaryPath("off-grid-copy")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      val written = sampleTimesOf(output)
      val rate = resolved.output.frameRate
      written.map { outputSlotOf(it, rate) } shouldBe
        packets
          .take(resolved.copyPrefixOf(packets).shouldBeInstanceOf<CopyPrefix.Packets>().count)
          .map {
            outputSlotOf(it.pts, rate)
          }.sorted()
      written.filter { it < gridEnd } shouldBe sampleTimesOf(landscape).filter { it < gridEnd }

      remove(output)
    }

  @Test
  fun `copies a clip whose sound outlasts its picture without stretching a sample`() =
    runTest(timeout = TIMEOUT) {
      val offGrid = TestScratch.directory + "filmstrip-apple-copy-short-picture.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(
          offGrid,
          FrameRate.of(OFF_GRID_RATE),
          SHORT_FRAMES,
          SHORT_PICTURE,
          COPY_SOUND,
          encodesAudio = true,
        )
      }

      val composition = compositionOf { clip(MediaSource.ofPath(offGrid)) }
      filmstrip
        .plan(composition, ExportSpec())
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.path shouldBe ExportPath.Copy

      val output = temporaryPath("short-picture-copy")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      videoSamplesOf(output) shouldBe videoSamplesOf(offGrid)

      remove(output)
      remove(offGrid)
    }

  @Test
  fun `copies a clip at the times its source holds each sample`() =
    runTest(timeout = TIMEOUT) {
      val source = TestScratch.directory + "filmstrip-apple-copy-whole-tick.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(
          source,
          FrameRate.of(WHOLE_TICK_RATE),
          INDEXED_FRAMES,
          1.seconds * INDEXED_FRAMES / WHOLE_TICK_RATE,
        )
      }

      val composition = compositionOf { clip(MediaSource.ofPath(source)) }
      filmstrip
        .plan(composition, ExportSpec())
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.path shouldBe ExportPath.Copy

      val output = temporaryPath("whole-tick-copy")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      videoSamplesOf(output) shouldBe videoSamplesOf(source)

      remove(output)
      remove(source)
    }

  @Test
  fun `writes every frame on its own time at a rate the timescale divides`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.of(WHOLE_TICK_RATE), SLOT_ROUNDING, "whole-tick-rate")
    }

  @Test
  fun `writes every frame on its slot at a rate the timescale does not divide`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.of(UNEVEN_RATE), MEDIA_TICK, "uneven-rate")
    }

  @Test
  fun `writes every frame on its slot at an NTSC rate with a still held a second`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.ntsc(30), MEDIA_TICK, "ntsc-rate", still = 1.seconds)
    }

  @Test
  fun `exports an NTSC source on its own grid when no rate is asked for`() =
    runTest(timeout = TIMEOUT) {
      val composition = compositionOf { clip(MediaSource.ofPath(fixture(NtscClip.FILE_NAME))) }
      val spec = ExportSpec(heightPx = NTSC_HALF_HEIGHT)
      val plan = filmstrip.plan(composition, spec).shouldBeInstanceOf<Verdict.Capable>().plan
      plan.path shouldBe ExportPath.Transcode
      plan.output.frameRate shouldBe NtscClip.RATE

      val output = temporaryPath("ntsc-source")
      val written = loopExported(composition, spec, output)
      val times = sampleTimesOf(output)
      remove(output)

      written.video?.frameRate shouldBe NtscClip.RATE
      val slots = outputSlotOf(NtscClip.DURATION, NtscClip.RATE)
      withClue("the export wrote ${times.size} frames where the grid holds $slots: $times") {
        times.size.toLong() shouldBe slots
      }
      times.forEachIndexed { index, time ->
        val slot = outputSlotTime(index.toLong(), NtscClip.RATE)
        withClue("frame $index was written at $time, off its slot at $slot") {
          ((time - slot).absoluteValue <= MEDIA_TICK).shouldBeTrue()
        }
      }
    }

  private suspend fun assertWritesEveryFrameOnItsSlot(
    frameRate: FrameRate,
    tolerance: Duration,
    name: String,
    still: Duration = STILL_RUN,
  ) {
    val written = TestScratch.directory + "filmstrip-apple-$name.mov"
    withContext(Dispatchers.Default) {
      writeOffGridClip(
        written,
        frameRate,
        INDEXED_FRAMES,
        1.seconds * INDEXED_FRAMES * frameRate.denominator / frameRate.numerator,
      )
    }

    val composition =
      compositionOf {
        clip(MediaSource.ofPath(written))
        image(ImageSource.ofPath(photoFile()), still)
      }
    val spec = ExportSpec(frameRate = frameRate)
    val resolved = resolved(composition, spec)

    val output = temporaryPath(name)
    filmstrip.exportOrFail(composition, spec, output)

    val times = sampleTimesOf(output)
    val slots = outputSlotOf(resolved.duration, frameRate)
    withClue("the export wrote ${times.size} frames where the grid holds $slots: $times") {
      times.size.toLong() shouldBe slots
    }
    times.forEachIndexed { index, time ->
      val slot = outputSlotTime(index.toLong(), frameRate)
      withClue("frame $index was written at $time, off its slot at $slot") {
        ((time - slot).absoluteValue <= tolerance).shouldBeTrue()
      }
    }

    val lowered = resolved.toAvComposition()
    (0 until INDEXED_FRAMES).forEach { index ->
      val at = outputSlotTime(index.toLong(), frameRate)
      val thumbnail = frameOf(lowered.composition, lowered.videoComposition, at)
      withClue("the thumbnail at $at") { frameIndexOf(thumbnail) shouldBe index }
    }

    remove(output)
    remove(written)
  }

  private fun assertShows(
    frame: FrameProbe,
    expected: FrameProbe,
    other: FrameProbe,
    what: String,
  ) {
    val near = differenceOf(frame, expected)
    val far = differenceOf(frame, other)
    withClue("$what sits $near from the clip it should show and $far from the other one") {
      (near < far).shouldBeTrue()
    }
  }

  private fun differenceOf(
    first: FrameProbe,
    second: FrameProbe,
  ): Int =
    (0 until PICTURE_GRID).sumOf { row ->
      (0 until PICTURE_GRID).sumOf { column ->
        val x = (column + HALF) / PICTURE_GRID
        val y = (row + HALF) / PICTURE_GRID
        distance(first.average(x, y), second.average(x, y))
      }
    }

  private companion object {
    const val FIXTURE_RATE = 30

    const val NTSC_HALF_HEIGHT = 120

    val COPY_TRIM_END = 1_010.milliseconds
    val COPY_SOUND = 1_030.milliseconds

    const val WHOLE_TICK_RATE = 48
    const val UNEVEN_RATE = 32
    const val INDEXED_FRAMES = 26

    val STILL_RUN = 500.milliseconds
  }
}
