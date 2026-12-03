package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BRIGHTER
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.ffprobe
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.CopyPrefix
import dev.jordond.filmstrip.transform.internal.copy.copyPrefixOf
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegCopyMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `copies an untouched clip instead of re-encoding it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-copy", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.landscape.absolutePath)) }

      val verdict = fixture.filmstrip.plan(composition, ExportSpec())
      val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
      plan.path shouldBe ExportPath.Copy
      plan.output.videoCodec shouldBe VideoCodec.H264
      plan.output.audioCodec shouldBe AudioCodec.Aac

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("h264 aac") shouldBe true
      val drift = abs(output.length() - fixture.landscape.length())
      withClue("the copy wrote ${output.length()} bytes against the source's ${fixture.landscape.length()}") {
        (drift <= CONTAINER_DRIFT_BYTES).shouldBeTrue()
      }

      output.delete()
    }

  @Test
  fun `opens a copied window on the sync sample the planner resolved`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-snapped-trim", ".mp4").also { it.delete() }
      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val composition =
        compositionOf {
          clip(source) {
            trim(TimeRange.of(TRIM_START, TRIM_END))
            snapWithin(SNAP_WITHIN)
          }
        }

      val negotiated =
        fixture
          .plannedLowering(composition, ExportSpec(), listOf(source))
          .export.composition
          .shouldNotBeNull()
      val opensAt =
        negotiated.tracks
          .single()
          .clips
          .single()
          .start
      val keyFrame = keyFrameAtOrBefore(fixture.long.absolutePath, TRIM_START)
      withClue("the window was meant to open between two sync samples") { (keyFrame < TRIM_START).shouldBeTrue() }
      opensAt shouldBe keyFrame

      val plan =
        fixture.filmstrip
          .plan(composition, ExportSpec())
          .shouldBeInstanceOf<Verdict.Capable>()
          .plan
      plan.path shouldBe ExportPath.Copy
      plan.copyBlockedBy shouldBe emptyList()

      fixture.exported(plan, output)

      ffprobe(output.absolutePath).endsWith("h264 aac") shouldBe true
      withClue("the copy wrote ${output.length()} bytes against the source's ${fixture.long.length()}") {
        (output.length() < fixture.long.length() / 2).shouldBeTrue()
      }

      withClue("the copy did not open on the frame at $opensAt that the plan resolved to") {
        fixture
          .frameAt(output.absolutePath, Duration.ZERO)
          .contentEquals(fixture.frameAt(fixture.long.absolutePath, opensAt))
          .shouldBeTrue()
      }

      val prefix =
        negotiated.copyPrefixOf(sourcePackets(fixture.long.absolutePath)).shouldBeInstanceOf<CopyPrefix.Packets>()
      videoPacketTimes(output.absolutePath).size shouldBe prefix.count

      output.delete()
    }

  @Test
  fun `leaves a cut at the default snap where it was asked and re-encodes it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-unsnapped-trim", ".mp4").also { it.delete() }
      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val composition = compositionOf { clip(source) { trim(TimeRange.of(TRIM_START, TRIM_END)) } }

      withClue("the cut was meant to sit between two sync samples") {
        (keyFrameAtOrBefore(fixture.long.absolutePath, TRIM_START) < TRIM_START).shouldBeTrue()
      }
      val negotiated =
        fixture
          .plannedLowering(composition, ExportSpec(), listOf(source))
          .export.composition
          .shouldNotBeNull()
      negotiated.tracks
        .single()
        .clips
        .single()
        .start shouldBe TRIM_START

      val plan =
        fixture.filmstrip
          .plan(composition, ExportSpec())
          .shouldBeInstanceOf<Verdict.Capable>()
          .plan
      plan.path shouldBe ExportPath.Transcode
      plan.copyBlockedBy shouldContain CopyBlocker.TrimNotOnSyncSample

      fixture.exported(plan, output)

      videoPacketTimes(output.absolutePath).size.toLong() shouldBe negotiated.videoSlots

      output.delete()
    }

  @Test
  fun `keeps a snapped cut precise once an effect forces a re-encode`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val composition =
        compositionOf {
          clip(source) {
            trim(TimeRange.of(TRIM_START, TRIM_END))
            snapWithin(SNAP_WITHIN)
            effects { brightness(BRIGHTER) }
          }
        }

      val plan =
        fixture.filmstrip
          .plan(composition, ExportSpec())
          .shouldBeInstanceOf<Verdict.Capable>()
          .plan

      plan.path shouldBe ExportPath.Transcode
      plan.copyBlockedBy shouldContain CopyBlocker.ClipHasEffects
      fixture
        .plannedTracks(composition, ExportSpec(), listOf(source))
        .single()
        .clips
        .single()
        .start shouldBe TRIM_START
    }

  @Test
  fun `copies a video-only clip without refusing the export over the missing audio stream`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val silent = silencedCopyOf(fixture.landscape)
      val output = File.createTempFile("filmstrip-copy-silent", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(silent.absolutePath)) }

      val verdict = fixture.filmstrip.plan(composition, ExportSpec())
      val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
      plan.path shouldBe ExportPath.Copy

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath) shouldBe "640x360 30/1 h264"

      output.delete()
      silent.delete()
    }

  @Test
  fun `writes exactly the grid when the window ends on a whole reorder group`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val written = copiedWindow(WHOLE_GROUP_END)

      withClue("the copy wrote ${written.packets} video packets on a grid of ${written.slots}") {
        written.packets shouldBe written.slots
      }
      written.slotsCovered shouldBe (0 until written.slots).toList()
      withClue("the audio runs ${written.audio}, short of the ${written.gridEnd} grid") {
        (written.audio >= written.gridEnd).shouldBeTrue()
      }
    }

  @Test
  fun `writes no more than the source's reorder depth past a grid ending inside a reorder group`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val written = copiedWindow(SPLIT_GROUP_END)
      val residue = written.packets - written.slots
      val depth = reorderDepth(fixture.long.absolutePath)

      withClue("the window was meant to end inside a reorder group") { (residue > 0).shouldBeTrue() }
      withClue("the copy wrote $residue frames past the grid, where the source reorders $depth") {
        (residue <= depth).shouldBeTrue()
      }
      written.slotsCovered.take(written.slots) shouldBe (0 until written.slots).toList()
      withClue("the audio runs ${written.audio}, short of the ${written.gridEnd} grid") {
        (written.audio >= written.gridEnd).shouldBeTrue()
      }
    }

  @Test
  fun `a copy of a frame or two runs as long as its grid`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      SHORT_ENDS.forEach { end ->
        val written = copiedWindow(end)
        val frame = outputSlotTime(1, written.rate)

        withClue(
          "the copy to $end wrote ${written.packets} packets on ${written.slots} slots, video ${written.video}, " +
            "audio ${written.audio}, reported ${written.duration}, grid ${written.gridEnd}",
        ) {
          (written.packets >= written.slots).shouldBeTrue()
          if (written.packets == written.slots) {
            (written.video - written.gridEnd).absoluteValue shouldBeLessThan CONTAINER_TICK
          }
          (written.video >= written.gridEnd - CONTAINER_TICK).shouldBeTrue()
          (written.audio >= end - CONTAINER_TICK).shouldBeTrue()
          (written.audio < end + frame).shouldBeTrue()
          val longest = maxOf(written.video, written.audio)
          (written.duration - longest).absoluteValue shouldBeLessThan frame
        }
      }
    }

  private suspend fun copiedWindow(end: Duration): CopiedWindow {
    val output = File.createTempFile("filmstrip-copy-grid", ".mp4").also { it.delete() }
    val source = MediaSource.ofPath(fixture.long.absolutePath)
    val composition = compositionOf { clip(source) { trim(TimeRange.of(Duration.ZERO, end)) } }

    val negotiated =
      fixture
        .plannedLowering(composition, ExportSpec(), listOf(source))
        .export.composition
        .shouldNotBeNull()
    val plan =
      fixture.filmstrip
        .plan(composition, ExportSpec())
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan
    plan.path shouldBe ExportPath.Copy

    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    val rate = negotiated.output.frameRate
    val presented = videoPacketTimes(output.absolutePath)
    val written =
      CopiedWindow(
        slots = negotiated.videoSlots.toInt(),
        packets = presented.size,
        slotsCovered = presented.sorted().map { outputSlotOf(it, rate).toInt() },
        gridEnd = outputSlotTime(negotiated.videoSlots, rate),
        audio = audioDuration(output.absolutePath),
        video = probed(output.absolutePath, "v:0", "stream=duration").trim().toDouble().seconds,
        duration = finished.info.duration,
        rate = rate,
      )
    output.delete()
    return written
  }

  private class CopiedWindow(
    val slots: Int,
    val packets: Int,
    val slotsCovered: List<Int>,
    val gridEnd: Duration,
    val audio: Duration,
    val video: Duration,
    val duration: Duration,
    val rate: FrameRate,
  )

  private fun videoPacketTimes(path: String): List<Duration> =
    probed(path, "v:0", "packet=pts_time")
      .lineSequence()
      .mapNotNull { it.substringBefore(',').trim().toDoubleOrNull() }
      .map { it.seconds }
      .toList()

  private fun sourcePackets(path: String): List<CopyPacket> =
    probed(path, "v:0", "packet=pts_time,flags")
      .lineSequence()
      .filter { it.isNotBlank() }
      .map { line ->
        CopyPacket(
          line
            .substringBefore(',')
            .trim()
            .toDouble()
            .seconds,
          line.substringAfter(',').startsWith('K'),
        )
      }.toList()

  private fun audioDuration(path: String): Duration = probed(path, "a:0", "stream=duration").trim().toDouble().seconds

  private fun reorderDepth(path: String): Int = probed(path, "v:0", "stream=has_b_frames").trim().toInt()

  private fun probed(
    path: String,
    stream: String,
    entries: String,
  ): String {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-select_streams",
        stream,
        "-show_entries",
        entries,
        "-of",
        "csv=p=0",
        path,
      ).start()
    val output = process.inputReader().readText()
    process.waitFor()
    return output
  }

  private fun silencedCopyOf(source: File): File {
    val target = File.createTempFile("filmstrip-silent-source", ".mp4")
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-hide_banner",
      "-loglevel",
      "error",
      "-i",
      source.absolutePath,
      "-an",
      "-c",
      "copy",
      target.absolutePath,
    ).start().waitFor()
    return target
  }

  private fun keyFrameAtOrBefore(
    path: String,
    at: Duration,
  ): Duration {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-skip_frame",
        "nokey",
        "-show_entries",
        "frame=pts_time",
        "-of",
        "csv=p=0",
        path,
      ).start()
    val output = process.inputReader().readText()
    process.waitFor()
    return output
      .lineSequence()
      .mapNotNull { it.substringBefore(',').trim().toDoubleOrNull() }
      .map { it.seconds }
      .filter { it <= at }
      .max()
  }

  private companion object {
    val TRIM_START = 4_500.milliseconds
    val TRIM_END = 7_250.milliseconds

    val SNAP_WITHIN = 2.seconds

    const val CONTAINER_DRIFT_BYTES = 64L

    val SHORT_ENDS = listOf(21.milliseconds, 22.milliseconds, 40.milliseconds, 67.milliseconds)

    val CONTAINER_TICK = 1.milliseconds

    val WHOLE_GROUP_END = 1_010.milliseconds
    val SPLIT_GROUP_END = 1_040.milliseconds
  }
}
