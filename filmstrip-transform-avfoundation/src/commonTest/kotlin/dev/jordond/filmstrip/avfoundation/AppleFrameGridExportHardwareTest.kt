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

/**
 * Exports read for when each frame is written against the output frame grid.
 *
 * Covers clips trimmed off the grid, copied samples and rates the timescale does and does not divide.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleFrameGridExportHardwareTest : AppleExportCase() {
  /**
   * A clip trimmed off the frame grid, handed to the next one on it.
   *
   * 1.010 s is 30.3 slots at 30 fps and rounds down, and 1.020 s is 30.6 and rounds up, so the seam moves to either
   * side of where the plan put it. The second fixture is the first one's pattern turned a third of the way round the
   * color wheel, so which clip a frame came from reads off which of the two it sits closer to.
   */
  @Test
  fun `hands a clip trimmed off the frame grid to the next one on it`() =
    runTest(timeout = TIMEOUT) {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")

      listOf(1_010.milliseconds, 1_020.milliseconds).forEach { length ->
        val composition =
          compositionOf {
            clip(MediaSource.of(first)) { trim(Duration.ZERO, length) }
            clip(MediaSource.of(second)) { trim(Duration.ZERO, 1.seconds) }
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

  /**
   * A primary that starts part way into a slot writes every frame once, on the grid.
   *
   * 17 ms is 0.51 of a slot at 30 fps and 16 ms is 0.48, so one start rounds up and the other down. The clip's first
   * frame lands on the slot its start rounds to, and the fill holds every slot before that one.
   */
  @Test
  fun `opens a primary that starts inside a slot on the slot its start rounds to`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val picture = spreadOf(frameOf(landscape))

      listOf(17.milliseconds, 16.milliseconds).forEach { start ->
        val composition =
          compositionOf {
            track {
              clip(MediaSource.of(landscape)) { trim(Duration.ZERO, 2.seconds) }
              startAt(start)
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

  /**
   * A copy trimmed off the frame grid writes the source's own samples and stops on the plan's grid, on the frames its
   * preview shows.
   *
   * 1.010 s is 30.3 frames of the fixture, so the copy stops on the grid's 30 frames and drops the sample shown from
   * 1.000 s. What it writes is the shared prefix of the source's samples, which takes in any reference presented past
   * the grid that a frame on it decodes from.
   */
  @Test
  fun `copies a clip trimmed off the frame grid up to the grid`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition = compositionOf { clip(MediaSource.of(landscape)) { trim(Duration.ZERO, COPY_TRIM_END) } }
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

  /**
   * A copy of a clip whose sound outlasts its picture writes the picture's own samples, each as long as the source
   * shows it.
   *
   * The picture runs 1.000 s at 25 fps inside 1.030 s of sound, which is 25.75 slots, so a clip laid on the grid would
   * run a slot past the picture and stretch its last sample over it.
   */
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

      val composition = compositionOf { clip(MediaSource.of(offGrid)) }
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

  /**
   * A copy of a 48 fps clip written at a timescale that names each frame exactly, which 600 a second does not, keeps
   * every sample at the time and for the length its source holds it.
   */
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

      val composition = compositionOf { clip(MediaSource.of(source)) }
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

  /**
   * A clip at 48 fps and a still after it, at a rate the backend's timescale divides, exported at that rate.
   *
   * Every frame, the still's included, is written on its slot's own time, one a slot, and a thumbnail rendered from
   * the same lowering at each of the clip's slots shows that slot's frame.
   */
  @Test
  fun `writes every frame on its own time at a rate the timescale divides`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.of(WHOLE_TICK_RATE), SLOT_ROUNDING, "whole-tick-rate")
    }

  /**
   * A clip at 32 fps and a still after it, at a rate the backend's timescale does not divide, exported at that rate.
   *
   * Every frame, the still's included, is written on its own slot to within a tick, one a slot, and a thumbnail
   * rendered from the same lowering at each of the clip's slots shows that slot's frame rather than one on some other
   * cadence.
   */
  @Test
  fun `writes every frame on its slot at a rate the timescale does not divide`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.of(UNEVEN_RATE), MEDIA_TICK, "uneven-rate")
    }

  /**
   * A clip at 30000/1001 and a still held a second after it, exported at that rate. The still's frames are cut from
   * the seed movie, so the seed has to be written on the NTSC grid too.
   */
  @Test
  fun `writes every frame on its slot at an NTSC rate with a still held a second`() =
    runTest(timeout = TIMEOUT) {
      assertWritesEveryFrameOnItsSlot(FrameRate.ntsc(30), MEDIA_TICK, "ntsc-rate", still = 1.seconds)
    }

  /**
   * The NTSC fixture with no rate asked for, at half its height so the export transcodes. The plan keeps the source's
   * rate and the file carries one frame on each of its slots.
   */
  @Test
  fun `exports an NTSC source on its own grid when no rate is asked for`() =
    runTest(timeout = TIMEOUT) {
      val composition = compositionOf { clip(MediaSource.of(fixture(NtscClip.FILE_NAME))) }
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

  /**
   * Exports a clip written at [frameRate] followed by a still, at that same rate, and asserts every frame lands within
   * [tolerance] of its own slot, one a slot, and that a thumbnail of the same lowering at each of the clip's slots
   * shows that slot's frame. The still's frames are cut from the seed for [frameRate], so the seed is held to the grid
   * too.
   */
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
        clip(MediaSource.of(written))
        image(ImageSource.of(photoFile()), still)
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

  /**
   * Asserts [frame] reads as [expected] rather than as [other], measured over a grid of patches across all three.
   */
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

  /**
   * How far apart two frames read, summed over a grid of patches at the same place in each.
   */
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
    // The fixtures' own rate, asked for by the cases that count frames, so every frame written is one the source holds.
    const val FIXTURE_RATE = 30

    // Half the NTSC fixture's height, so the export transcodes rather than copies the source's own frames through.
    const val NTSC_HALF_HEIGHT = 120

    // A trim end 0.3 of a frame past a frame of the fixture, and sound running 0.75 of a slot past a picture, both of
    // which a copy keeps exactly.
    val COPY_TRIM_END = 1_010.milliseconds
    val COPY_SOUND = 1_030.milliseconds

    // A rate the backend's timescale divides into whole ticks, one it does not, and a clip short enough to index every
    // frame of it at either.
    const val WHOLE_TICK_RATE = 48
    const val UNEVEN_RATE = 32
    const val INDEXED_FRAMES = 26

    // How long the still after that clip holds, a whole number of slots at either rate.
    val STILL_RUN = 500.milliseconds
  }
}
