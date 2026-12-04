package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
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

class FfmpegLoopingReadMediaTest {
  private val fixture = FfmpegExportFixture()
  private val draw = FilterFrames()

  private val repeatable = Filmstrip { ffmpegBackend(FfmpegConfig(threads = 1)) }

  @Test
  fun `a looping whole clip exports what its passes do as separate clips`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertIdentical(fixture.landscape)
    }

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

  private class Edits(
    val looped: Composition,
    val plain: Composition,
    val laid: List<ResolvedClip>,
    val frameRate: FrameRate,
  )

  private suspend fun editsOf(
    file: File,
    trim: TimeRange?,
    speed: Double,
  ): Edits {
    val source = MediaSource.ofPath(file.absolutePath)
    val length =
      trim?.duration
        ?: fixture.filmstrip
          .probe(source)
          .shouldBeInstanceOf<ProbeResult.Success>()
          .info.duration
    val run = length / speed * PASSES_TIMES_TWO / 2
    val bed = File.createTempFile("loop-bed", ".wav").apply { deleteOnExit() }
    run(hostFfmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=d=${run.toDouble(DurationUnit.SECONDS)}", bed.path)
    val bedSource = MediaSource.ofPath(bed.path)
    val bedTrack = Track(listOf(Clip(bedSource)), content = TrackContent.Audio)

    val looped =
      Composition(
        listOf(Track(listOf(Clip(source, trim = trim, speed = ClipSpeed.Constant(speed))), looping = true), bedTrack),
      )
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
    val passes =
      laid.map {
        Clip(
          source,
          trim = TimeRange.of(it.start, it.end),
          speed = ClipSpeed.Constant(checkNotNull(it.speed.constantFactor)),
        )
      }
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
        .export(composition, SPEC, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return output
  }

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
