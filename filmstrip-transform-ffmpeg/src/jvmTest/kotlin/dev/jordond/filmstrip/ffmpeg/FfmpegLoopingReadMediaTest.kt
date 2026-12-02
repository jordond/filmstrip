package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.ThreeAudioMatroska
import dev.jordond.filmstrip.test.ThreeAudioTs
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeEmpty
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * A looping clip, its picture and its sound each read once a pass off a list, against the same passes laid as separate
 * clips of the same source on a plain track. Every frame the two exports hold has to match, and every sample of a
 * sound the decoder reads the same way on every pass.
 *
 * One decoder reads every pass of a list. An AAC sound coded with noise substitution draws its noise bands from that
 * decoder's running generator, and a pass opening on the first packet of a TS or Matroska file starts with the last
 * frame of the pass before it, so the fixtures, all such sounds, are compared by their picture only. A tone coded
 * without noise substitution is compared sample for sample.
 */
class FfmpegLoopingReadMediaTest {
  private val fixture = FfmpegExportFixture()
  private val draw = FilterFrames()

  // A rate controlled encode on several threads writes different pictures from the same frames on every run, so both
  // exports encode on one thread, where equal frames in are equal frames out.
  private val repeatable = Filmstrip { ffmpegBackend(FfmpegConfig(threads = 1)) }

  @Test
  fun `a looping whole clip exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertIdentical(fixture.landscape)
    }

  // The window opens off a key frame and off a whole second, so the entry seeks ahead of it and the pass counts back.
  @Test
  fun `a looping window in the middle of a source exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertIdentical(fixture.long, WINDOW)
    }

  @Test
  fun `a looping retimed clip exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertIdentical(fixture.long, WINDOW, speed = 2.0)
      assertIdentical(fixture.long, WINDOW, speed = 0.5)
    }

  @Test
  fun `a looping tone exports what its passes do as separate clips sample for sample`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val tone = tone()
      assertIdentical(tone, samples = true)
      assertIdentical(tone, WINDOW, samples = true)
      assertIdentical(tone, WINDOW, speed = 2.0, samples = true)
    }

  // A transport stream counts its start from the streams an input reads, and its list counts from the file's.
  @Test
  fun `a looping transport stream exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      val transport = File(fixture.fixtures, ThreeAudioTs.fileName)
      if (!transport.isFile) return@runTest
      assertIdentical(transport)
    }

  @Test
  fun `a looping Matroska exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      val matroska = File(fixture.fixtures, ThreeAudioMatroska.fileName)
      if (!matroska.isFile) return@runTest
      assertIdentical(matroska)
    }

  // A transport stream whose sound starts after its picture counts the sound's list on the picture's clock, so every
  // pass of the sound lands where a plain track has it. The window opens inside the file, clear of its first packet.
  @Test
  fun `a looping transport stream whose sound starts late keeps its sound where a plain track has it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val late = File.createTempFile("late-audio", ".ts").apply { deleteOnExit() }
      val clip = tone().absolutePath
      run(
        hostFfmpeg,
        "-y",
        "-v",
        "error",
        "-i",
        clip,
        "-itsoffset",
        LATE_BY,
        "-i",
        clip,
        "-map",
        "0:v",
        "-map",
        "1:a",
        "-c",
        "copy",
        "-muxdelay",
        "0",
        "-muxpreload",
        "0",
        late.path,
      )

      assertIdentical(late, WINDOW, samples = true)
    }

  // The preview lowers through the same graph, so it reads the list too and draws what the plain track draws on every
  // slot of the first two passes.
  @Test
  fun `a preview of a looping clip draws what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val edits = editsOf(fixture.long, WINDOW, speed = 1.0)
      val rate = edits.frameRate
      val slots =
        (
          edits.laid[1]
            .span.endExclusive
            .shouldNotBeNull()
            .toDouble(DurationUnit.SECONDS) * rate.toDouble()
        ).toInt()

      val looped = draw.framesAs(edits.looped, Duration.ZERO, slots, SPEC) { md5(it) }
      val plain = draw.framesAs(edits.plain, Duration.ZERO, slots, SPEC) { md5(it) }

      looped shouldBe plain
    }

  /**
   * A looping edit of one clip, and the same passes written out as separate clips.
   *
   * @property laid The passes the planner laid for [looped].
   */
  private class Edits(
    val looped: Composition,
    val plain: Composition,
    val laid: List<ResolvedClip>,
    val frameRate: FrameRate,
  )

  // Two and a half passes under a bed that sets the run, so the last pass is cut. The plain track's clips take their
  // windows from the passes the planner laid rather than from lengths worked out here.
  private suspend fun editsOf(
    file: File,
    trim: TimeRange?,
    speed: Double,
  ): Edits {
    val source = MediaSource.of(file.absolutePath)
    val length =
      trim?.duration
        ?: fixture.filmstrip
          .probe(source)
          .shouldBeInstanceOf<ProbeResult.Success>()
          .info.duration
    val run = length / speed * PASSES_TIMES_TWO / 2
    val bed = File.createTempFile("loop-bed", ".wav").apply { deleteOnExit() }
    run(hostFfmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=d=${run.toDouble(DurationUnit.SECONDS)}", bed.path)
    val bedSource = MediaSource.of(bed.path)
    val bedTrack = Track(listOf(Clip(bedSource)), content = TrackContent.Audio)

    val looped = Composition(listOf(Track(listOf(Clip(source, trim = trim, speed = speed)), looping = true), bedTrack))
    val lowering = fixture.plannedLowering(looped, SPEC, listOf(source, bedSource))
    val negotiated = lowering.export.composition.shouldNotBeNull()
    val laid = negotiated.tracks.first().clips
    withClue("the run lays ${laid.size} passes and cuts the last") {
      laid shouldHaveSize (PASSES_TIMES_TWO + 1) / 2
      (laid.last().end < laid.first().end).shouldBeTrue()
    }
    val lowered = lowering.graph.shouldNotBeNull()
    withClue("the looping clip reads its picture and its sound off a list each") {
      lowered.inputs.count { it.source is InputSource.OfPasses } shouldBe 2
    }
    val passes = laid.map { Clip(source, trim = TimeRange.of(it.start, it.end), speed = it.speed) }
    val plain = Composition(listOf(Track(passes), bedTrack))
    return Edits(looped, plain, laid, negotiated.output.frameRate)
  }

  private suspend fun assertIdentical(
    file: File,
    trim: TimeRange? = null,
    speed: Double = 1.0,
    samples: Boolean = false,
  ) {
    val edits = editsOf(file, trim, speed)
    val looped = exported(edits.looped)
    val plain = exported(edits.plain)

    withClue("${file.name} over $trim at $speed, every frame's time and checksum") {
      decoded(looped, "0:v", "framemd5") shouldBe decoded(plain, "0:v", "framemd5")
    }
    if (samples) {
      withClue("${file.name} over $trim at $speed, every sample") {
        decoded(looped, "0:a", "md5") shouldBe decoded(plain, "0:a", "md5")
      }
    }
    looped.delete()
    plain.delete()
  }

  // A picture whose key frames fall off WINDOW's opening and a sine coded with no noise substitution, so a decoder
  // reads every pass of it the same way.
  private fun tone(): File {
    val tone = File.createTempFile("loop-tone", ".mp4").apply { deleteOnExit() }
    val seconds = TONE_LENGTH.toString()
    run(
      hostFfmpeg,
      "-y",
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "testsrc2=size=320x240:rate=30:d=$seconds",
      "-f",
      "lavfi",
      "-i",
      "sine=frequency=330:sample_rate=48000:d=$seconds",
      "-c:v",
      "libx264",
      "-g",
      "48",
      "-c:a",
      "aac",
      "-aac_pns",
      "0",
      tone.path,
    )
    return tone
  }

  private suspend fun exported(composition: Composition): File {
    val output = File.createTempFile("filmstrip-loop", ".mp4").also { it.delete() }
    val finished =
      repeatable
        .export(composition, SPEC, MediaSink.of(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return output
  }

  // Decoded by ffmpeg itself, so the two files are compared by what a player would show and not by their bytes.
  private fun decoded(
    file: File,
    stream: String,
    format: String,
  ): String =
    run(hostFfmpeg, "-v", "error", "-i", file.path, "-map", stream, "-f", format, "-").also { it.shouldNotBeEmpty() }

  private fun run(vararg command: String): String {
    val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val output = process.inputStream.readBytes().decodeToString()
    withClue(command.joinToString(" ")) { process.waitFor() shouldBe 0 }
    return output
  }

  private fun md5(frame: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(frame).joinToString("") { "%02x".format(it) }

  private companion object {
    val SPEC = ExportSpec(heightPx = 240)
    val WINDOW = TimeRange.of(4_500.milliseconds, 6_200.milliseconds)
    const val PASSES_TIMES_TWO = 5
    const val LATE_BY = "0.3"
    const val TONE_LENGTH = 8
  }
}
