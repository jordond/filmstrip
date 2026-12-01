package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIRST_BLUE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.SEAM_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.SECOND_BLUE
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Shown
import dev.jordond.filmstrip.ffmpeg.support.WrittenFrame
import dev.jordond.filmstrip.ffmpeg.support.assertOnTheGrid
import dev.jordond.filmstrip.ffmpeg.support.indexedClip
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Exports and previews at an NTSC rate, read back through indexed clips that name their own frames.
 *
 * Every slot is checked, not just the ends, against the frame the shared grid and the shared nearest frame rule pick.
 */
class FfmpegFractionalRateMediaTest : FfmpegPreviewCase() {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a whole rate clip exported at an NTSC rate shows the nearest frame on every slot`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = indexedClip(FrameRate.of(SEAM_RATE), 2.seconds, blue = FIRST_BLUE)
      listOf(FrameRate.ntsc(30), FrameRate.ntsc(24)).forEach { rate ->
        assertNearestOnEverySlot(
          "one clip at ${rate.numerator}/${rate.denominator}",
          compositionOf { clip(MediaSource.of(source.absolutePath)) },
          mapOf(FIRST_BLUE to source),
          rate,
        )
      }
      source.delete()
    }

  @Test
  fun `a cut between two NTSC slots hands over on the slot the grid picks`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val first = indexedClip(FrameRate.of(SEAM_RATE), 2.seconds, blue = FIRST_BLUE)
      val second = indexedClip(FrameRate.of(SEAM_RATE), 2.seconds, blue = SECOND_BLUE)
      val composition =
        compositionOf {
          clip(MediaSource.of(first.absolutePath)) { trim(TimeRange.of(Duration.ZERO, BETWEEN_SLOTS)) }
          clip(MediaSource.of(second.absolutePath)) { trim(TimeRange.of(Duration.ZERO, 1.seconds)) }
        }
      assertNearestOnEverySlot(
        "a cut at $BETWEEN_SLOTS",
        composition,
        mapOf(FIRST_BLUE to first, SECOND_BLUE to second),
        FrameRate.ntsc(30),
      )
      first.delete()
      second.delete()
    }

  @Test
  fun `a clip at twice its speed at an NTSC rate shows the nearest frame on every slot`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = indexedClip(FrameRate.of(SEAM_RATE), 4.seconds, blue = FIRST_BLUE)
      val composition = compositionOf { clip(MediaSource.of(source.absolutePath)) { speed(2.0) } }
      assertNearestOnEverySlot("a clip at 2x", composition, mapOf(FIRST_BLUE to source), FrameRate.ntsc(24))
      source.delete()
    }

  // Half the fixture's height, so the export transcodes rather than copies the source's own frames through.
  @Test
  fun `an NTSC source exports on its own grid`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = File(fixture.fixtures, NtscClip.FILE_NAME)
      val composition = compositionOf { clip(MediaSource.of(source.absolutePath)) }
      val plan = fixture.plannedRun(composition, ExportSpec(heightPx = HALF_HEIGHT))
      plan.path shouldBe ExportPath.Transcode
      plan.output.frameRate shouldBe NtscClip.RATE

      val output = File.createTempFile("filmstrip-ntsc-source", ".mp4").also { it.delete() }
      val written = fixture.exported(plan, output).video.shouldNotBeNull()
      val frames = writtenFrames(output.absolutePath)
      output.delete()

      written.frameRate shouldBe NtscClip.RATE
      val slots = outputSlotsOf(TimeRange.of(Duration.ZERO, NtscClip.DURATION), NtscClip.RATE).count().toLong()
      assertOnTheGrid(frames, slots, NtscClip.RATE, "the NTSC source at its own rate")
    }

  // Exports [composition] at [rate] and checks the file lands on the grid with the expected frame on every slot, then
  // reads the preview from the head and from a seek into the middle against the same frames.
  private suspend fun assertNearestOnEverySlot(
    what: String,
    composition: Composition,
    sources: Map<Int, File>,
    rate: FrameRate,
  ) {
    val spec = ExportSpec(frameRate = rate)
    val blueOf = sources.entries.associate { (blue, file) -> MediaSource.of(file.absolutePath) to blue }
    val timesOf = sources.mapValues { (_, file) -> writtenFrames(file.absolutePath).map { it.time } }
    val laid = fixture.plannedTracks(composition, spec, blueOf.keys.toList()).single().clips
    val expected =
      laid
        .flatMap { clip ->
          val blue = blueOf.getValue(clip.source)
          outputSlotsOf(clip.span, rate).map { slot ->
            val target = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)
            slot to Shown(blue, nearestSourceFrame(timesOf.getValue(blue), target).shouldNotBeNull())
          }
        }.sortedBy { it.first }
        .map { it.second }

    val output = File.createTempFile("filmstrip-ntsc", ".mp4").also { it.delete() }
    fixture.exported(fixture.plannedRun(composition, spec), output)
    val written = writtenFrames(output.absolutePath)
    output.delete()

    assertOnTheGrid(written, expected.size.toLong(), rate, what)
    written.forEachIndexed { slot, frame ->
      withClue("$what, slot $slot of the file") { frame.shown shouldBe expected[slot] }
    }

    val previewed = previewFrames(composition, spec, 0, expected.size)
    previewed.forEachIndexed { slot, shown ->
      withClue("$what, slot $slot of the preview") { shown shouldBe expected[slot] }
    }

    val middle = expected.size / 2
    val seeked = previewFrames(composition, spec, middle, 1).single()
    withClue("$what, a preview seek to slot $middle") { seeked shouldBe expected[middle] }
  }

  // The [count] frames a preview opened on slot [from] shows from there. A timeline the preview cannot seek opens
  // earlier, at the start position it reports, and is read forward to the slot.
  private suspend fun previewFrames(
    composition: Composition,
    spec: ExportSpec,
    from: Int,
    count: Int,
  ): List<Shown?> {
    val rate = spec.frameRate.shouldNotBeNull()
    val stream =
      engine
        .openPreview(composition, spec, at = outputSlotTime(from.toLong(), rate))
        .shouldBeInstanceOf<PreviewStreamResult.Opened>()
        .stream
    return try {
      val opens = outputSlotOf(stream.startPosition, rate).toInt()
      List(from - opens + count) { index ->
        val pixels =
          withClue("the preview ran out before frame $index from slot $opens") {
            stream.next().shouldNotBeNull()
          }
        averaged(pixels).shown
      }.drop(from - opens)
    } finally {
      stream.close()
    }
  }

  // One RGBA preview frame averaged down to a single color, read the way a written frame is.
  private fun averaged(pixels: ByteArray): WrittenFrame {
    val sums = LongArray(RGBA)
    pixels.forEachIndexed { index, byte -> sums[index % RGBA] += (byte.toInt() and 0xFF).toLong() }
    val count = pixels.size / RGBA
    return WrittenFrame(
      time = Duration.ZERO,
      red = (sums[0] / count).toInt(),
      green = (sums[1] / count).toInt(),
      blue = (sums[2] / count).toInt(),
    )
  }

  private companion object {
    // 1.010 s is 30.27 slots at 30000/1001, so the cut sits between two slots and rounds down onto one.
    val BETWEEN_SLOTS = 1_010.milliseconds
    const val RGBA = 4
    const val HALF_HEIGHT = 120
  }
}
