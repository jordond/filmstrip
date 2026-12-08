package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegProber
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.AUDIO_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.hevcAlphaClip
import dev.jordond.filmstrip.ffmpeg.support.proRes4444Clip
import dev.jordond.filmstrip.ffmpeg.support.vp8AlphaClip
import dev.jordond.filmstrip.ffmpeg.support.vp9AlphaClip
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.movieLengthOf
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.PrimedAudio
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegProberReadMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a readable clip comes back with the tracks ffprobe found`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val probed =
        FfmpegProber(
          FfmpegRuntime.unshared(FfmpegConfig()),
        ).probe(MediaSource.ofPath(fixture.landscape.path))

      val info = probed.shouldBeInstanceOf<ProbeResult.Success>().info
      info.video.shouldNotBeNull().displaySize shouldBe Size(640, 360)
      info.audio.shouldNotBeNull().sampleRate shouldBe 48_000
    }

  @Test
  fun `a primed audio file reports the length its movie header gives`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val primed = File.createTempFile("filmstrip-primed", ".mp4").apply { writeBytes(PrimedAudio.mp4()) }
      try {
        val probed = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig())).probe(MediaSource.ofPath(primed.path))

        val duration = probed.shouldBeInstanceOf<ProbeResult.Success>().info.duration
        (duration - PrimedAudio.presentedLength).absoluteValue shouldBeLessThanOrEqualTo 1.microseconds
      } finally {
        primed.delete()
      }
    }

  @Test
  fun `a fragmented file with an edit reports the length its fragments present`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertProbedAtSharedLength(PrimedAudio.fragmentedMp4())
    }

  @Test
  fun `a fragmented file with no edit reports every tick of its fragments`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertProbedAtSharedLength(PrimedAudio.fragmentedMp4(edit = false))
    }

  @Test
  fun `a fragmented clip exports at the length its fragments present`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val bytes = PrimedAudio.fragmentedMp4()
      val shared = sharedLengthOf(bytes)
      val source = File.createTempFile("filmstrip-fragmented", ".mp4").apply { writeBytes(bytes) }
      val output = File.createTempFile("filmstrip-fragmented-out", ".mp4").also { it.delete() }
      try {
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(fixture.landscape.absolutePath))
            track(TrackContent.Audio) { clip(MediaSource.ofPath(source.path)) }
          }.withAudio(AudioSpec.AudioOnly)

        val finished =
          fixture.filmstrip
            .export(
              composition,
              ExportSpec(),
              MediaSink.ofPath(output.absolutePath),
            ).toList()
            .last()

        if (finished is ExportStatus.Failure) error(finished.error.message)
        val reported = finished.shouldBeInstanceOf<ExportStatus.Success>().info.duration
        val decoded = (decodedAudio(output.absolutePath).size.toDouble() / AUDIO_SAMPLE_RATE).seconds
        withClue("the export decodes to $decoded and reports $reported against $shared") {
          (reported - shared).absoluteValue shouldBeLessThanOrEqualTo AAC_FRAME
          (decoded - shared).absoluteValue shouldBeLessThanOrEqualTo AAC_FRAME
        }
      } finally {
        source.delete()
        output.delete()
      }
    }

  private suspend fun assertProbedAtSharedLength(bytes: ByteArray) {
    val file = File.createTempFile("filmstrip-fragmented", ".mp4").apply { writeBytes(bytes) }
    try {
      val probed = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig())).probe(MediaSource.ofPath(file.path))

      probed.shouldBeInstanceOf<ProbeResult.Success>().info.duration shouldBe sharedLengthOf(bytes)
    } finally {
      file.delete()
    }
  }

  private suspend fun sharedLengthOf(bytes: ByteArray): Duration =
    movieLengthOf(bytes.size.toLong()) { start, count ->
      bytes.copyOfRange(start.toInt(), minOf(bytes.size, start.toInt() + count))
    }.shouldNotBeNull()

  @Test
  fun `a prores 4444 clip with alpha reads as alpha and an opaque clip does not`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val prober = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig()))
      val alpha = proRes4444Clip(64, 64, red = 200, green = 40, blue = 40, alpha = 128)

      val clip = prober.probe(MediaSource.ofPath(alpha.path)).shouldBeInstanceOf<ProbeResult.Success>().info
      val opaque =
        prober
          .probe(
            MediaSource.ofPath(fixture.landscape.path),
          ).shouldBeInstanceOf<ProbeResult.Success>()
          .info

      clip.video.shouldNotBeNull().hasAlpha shouldBe true
      opaque.video.shouldNotBeNull().hasAlpha shouldBe false
    }

  @Test
  fun `a vp9 clip tagged with alpha keeps its alpha through libvpx`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val prober = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig()))
      val tagged = vp9AlphaClip(64, 64, 200, 40, 40, alpha = 128)
      val vp8 = vp8AlphaClip(64, 64, 200, 40, 40, alpha = 128)

      for (webm in listOf(tagged, vp8)) {
        val clip = prober.probe(MediaSource.ofPath(webm.path)).shouldBeInstanceOf<ProbeResult.Success>().info

        clip.video.shouldNotBeNull().hasAlpha shouldBe true
      }
    }

  @Test
  fun `an hevc clip written with an alpha layer reads as alpha`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val prober = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig()))

      for (encoded in listOf(HevcAlphaClips.HALF, HevcAlphaClips.OPAQUE)) {
        val clip =
          prober.probe(MediaSource.ofPath(hevcAlphaClip(encoded).path)).shouldBeInstanceOf<ProbeResult.Success>().info

        clip.video.shouldNotBeNull().hasAlpha shouldBe true
      }
    }

  @Test
  fun `a file ffprobe finds no track in is unreadable and names the file`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val junk = File.createTempFile("filmstrip-probe", ".mp4").apply { writeText("not a video") }
      try {
        val probed = FfmpegProber(FfmpegRuntime.unshared(FfmpegConfig())).probe(MediaSource.ofPath(junk.path))

        val error =
          probed
            .shouldBeInstanceOf<ProbeResult.Failure>()
            .error
            .shouldBeInstanceOf<FilmstripError.SourceUnreadable>()
        error.source shouldBe junk.path
        error.message shouldContain "ffprobe"
      } finally {
        junk.delete()
      }
    }

  @Test
  fun `a file read twice through one runtime spawns ffprobe once`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val prober = FfmpegProber(runtime)
      val source = MediaSource.ofPath(fixture.landscape.path)

      prober.probe(source)
      prober.probe(source)

      runtime.probeSpawns shouldBe 1
    }

  @Test
  fun `the source start answers from the spawn the probe made`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val toolchain = runtime.toolchain().shouldBeInstanceOf<ToolchainResult.Available>().toolchain
      val path = fixture.landscape.path

      runtime.probe(toolchain, path)
      val start = runtime.sourceStart(toolchain, path).shouldBeInstanceOf<ProbeAnswer.Answered<SourceStart?>>().value

      start.shouldNotBeNull().isDiscontinuous shouldBe false
      runtime.probeSpawns shouldBe 1
      runtime.sdColorSpawns shouldBe 0
    }

  @Test
  fun `the source start of a file nothing probed spawns once and the colour read after it spawns nothing`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val runtime = FfmpegRuntime.unshared(FfmpegConfig())
      val toolchain = runtime.toolchain().shouldBeInstanceOf<ToolchainResult.Available>().toolchain
      val path = fixture.landscape.path

      runtime.sourceStart(toolchain, path)
      runtime.sourceStart(toolchain, path)
      runtime.colorRead(toolchain, path)

      runtime.probeSpawns shouldBe 0
      runtime.sdColorSpawns shouldBe 1
    }

  @Test
  fun `a file that could not be read is read again once it is there`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val later = File.createTempFile("filmstrip-probe", ".mp4").apply { writeText("not a video yet") }
      try {
        val runtime = FfmpegRuntime.unshared(FfmpegConfig())
        val prober = FfmpegProber(runtime)
        val source = MediaSource.ofPath(later.path)

        prober.probe(source).shouldBeInstanceOf<ProbeResult.Failure>()
        fixture.landscape.copyTo(later, overwrite = true)

        prober.probe(source).shouldBeInstanceOf<ProbeResult.Success>()
        runtime.probeSpawns shouldBe 2
      } finally {
        later.delete()
      }
    }
}

private val AAC_FRAME: Duration = (PrimedAudio.AAC_FRAME.toDouble() / PrimedAudio.RATE).seconds
