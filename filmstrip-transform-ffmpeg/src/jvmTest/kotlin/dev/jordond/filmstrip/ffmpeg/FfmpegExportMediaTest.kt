package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.geometry.scale
import dev.jordond.filmstrip.effects.overlay.textOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FFMPEG_ENCODERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoders
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.ENCODE_DEADLINE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.ffprobe
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.DEFAULT_HDR_LADDER
import dev.jordond.filmstrip.transform.internal.encode.keyFrameIntervalOf
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

private const val TOLERANCE = 0.15

private const val SVT_AV1_VBR_SPREAD = 4.0

class FfmpegExportMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `reports every encoder the build carries, by name`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val result = fixture.filmstrip.capabilities()
      result.shouldBeInstanceOf<CapabilitiesResult.Success>()
      val video = result.capabilities.video
      withClue("expected at least one video encoder") { video.isNotEmpty().shouldBeTrue() }
      withClue("every ffmpeg encoder is named") { video.all { it.encoderName != null }.shouldBeTrue() }
      val reached =
        DEFAULT_HDR_LADDER.firstNotNullOfOrNull { codec -> video.firstOrNull { it.codec == codec } }
      val encodesHdr =
        FFMPEG_ENCODERS.values.flatten().any { it.name == reached?.encoderName && it.hdrPixelFormat != null }
      result.capabilities.supportsHdrEncoding shouldBe encodesHdr

      VideoCodec.entries.forEach { codec ->
        val ranked = codec.ffmpegEncoders().map { it.name }.filter { name -> video.any { it.encoderName == name } }
        result.capabilities.encoderFor(codec)?.encoderName shouldBe ranked.firstOrNull()
      }
    }

  @Test
  fun `encodes HEVC with the encoder the device ranked first`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-hevc", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.landscape.absolutePath)) }
      val spec = ExportSpec(heightPx = 240, videoCodec = VideoCodec.Hevc)

      val capabilities =
        fixture.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities
      val expected = capabilities.encoderFor(VideoCodec.Hevc).shouldNotBeNull().encoderName

      val statuses = fixture.filmstrip.export(composition, spec, MediaSink.ofPath(output.absolutePath)).toList()
      val finished = statuses.last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("hevc aac") shouldBe true
      probeField(output.absolutePath, "codec_tag_string") shouldBe "hvc1"
      withClue("the file was written by something other than $expected") {
        probeStreamTag(output.absolutePath, "encoder").endsWith(expected!!).shouldBeTrue()
      }

      output.delete()
    }

  @Test
  fun `probes a source through ffprobe`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val result =
        fixture.filmstrip
          .probe(
            MediaSource.ofPath(fixture.landscape.absolutePath),
          ).shouldBeInstanceOf<ProbeResult.Success>()
      val video = result.info.video.shouldNotBeNull()
      video.displaySize shouldBe Size(640, 360)
      video.frameRate shouldBe FrameRate.of(30)
      result.info.audio
        .shouldNotBeNull()
        .sampleRate shouldBe 48_000
      withClue("duration was ${result.info.duration}") {
        (result.info.duration in 1_800.milliseconds..2_300.milliseconds).shouldBeTrue()
      }
    }

  @Test
  fun `declines bytes holding no container`() =
    runTest(timeout = TIMEOUT) {
      val result = fixture.filmstrip.probe(MediaSource.ofBytes(byteArrayOf(1, 2, 3)))
      val failure = result.shouldBeInstanceOf<ProbeResult.Failure>()
      failure.error.shouldBeInstanceOf<FilmstripError.SourceUnreadable>()
    }

  @Test
  fun `reports a missing toolchain rather than a missing artifact`() =
    runTest(timeout = TIMEOUT) {
      val absent =
        Filmstrip {
          ffmpegBackend(FfmpegConfig(executablePath = "/nonexistent/ffmpeg"))
        }

      val failure =
        absent
          .probe(
            MediaSource.ofPath(fixture.landscape.absolutePath),
          ).shouldBeInstanceOf<ProbeResult.Failure>()
      failure.error.shouldBeInstanceOf<FilmstripError.ToolchainMissing>()
    }

  @Test
  fun `exports VP9 or the codec it falls back to without libvpx`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val capabilities =
        fixture.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities
      val output = File.createTempFile("filmstrip-vp9", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.landscape.absolutePath)) }
      val spec = ExportSpec(heightPx = 180, videoCodec = VideoCodec.Vp9)

      val verdict = fixture.filmstrip.plan(composition, spec)
      val plan =
        if (capabilities.encoderFor(VideoCodec.Vp9) != null) {
          verdict.shouldBeInstanceOf<Verdict.Capable>().plan.also { it.output.videoCodec shouldBe VideoCodec.Vp9 }
        } else {
          val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
          val fallback = degraded.adjustments.single { it.kind == AdjustmentKind.CodecFallback }
          fallback.requested shouldBe VideoCodec.Vp9.toString()
          fallback.resolved shouldBe
            degraded.plan.output.videoCodec
              .toString()
          degraded.plan
        }

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("${plan.output.videoCodec.toString().lowercase()} aac") shouldBe true

      output.delete()
    }

  @Test
  fun `writes VP8 into webm at the planned bitrate and key frame spacing`() =
    runTest(timeout = TIMEOUT) {
      assertNewCodecExport(VideoCodec.Vp8, Container.WebM, "vp8", noise = 30) {
        it *
          (1 - TOLERANCE)..it * (1 + TOLERANCE)
      }
    }

  @Test
  fun `writes AV1 into mp4 within the SVT-AV1 rate spread and at the planned key frame spacing`() =
    runTest(timeout = TIMEOUT) {
      assertNewCodecExport(VideoCodec.Av1, Container.Mp4, "av1", noise = 44) {
        it / SVT_AV1_VBR_SPREAD..it * SVT_AV1_VBR_SPREAD
      }
    }

  @Test
  fun `exports ALAC or the codec it falls back to without an ALAC encoder`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val capabilities =
        fixture.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities
      val output = File.createTempFile("filmstrip-alac", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.landscape.absolutePath)) }
      val spec = ExportSpec(heightPx = 180, audioCodec = AudioCodec.Alac)

      val verdict = fixture.filmstrip.plan(composition, spec)
      val plan =
        if (capabilities.audio.any { it.codec == AudioCodec.Alac }) {
          verdict.shouldBeInstanceOf<Verdict.Capable>().plan.also { it.output.audioCodec shouldBe AudioCodec.Alac }
        } else {
          val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
          val fallback = degraded.adjustments.single { it.kind == AdjustmentKind.CodecFallback }
          fallback.requested shouldBe AudioCodec.Alac.toString()
          fallback.resolved shouldBe
            degraded.plan.output.audioCodec
              .toString()
          degraded.plan
        }

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("h264 ${plan.output.audioCodec.toString().lowercase()}") shouldBe true

      output.delete()
    }

  @Test
  fun `writes a 1080p H264 stream near the bitrate the plan settled on`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available() || !fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-bitrate", ".mp4").also { it.delete() }
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(fixture.long.absolutePath)) {
            trim(TimeRange.of(0.milliseconds, 6_000.milliseconds))
            effects { scale(1080) }
          }
        }
      val plan = fixture.plannedRun(composition, ExportSpec(videoCodec = VideoCodec.H264))
      plan.output.size shouldBe Size(1920, 1080)
      val planned = plan.output.bitrate.shouldNotBeNull()
      planned shouldBe resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, plan.output.size, plan.output.frameRate)

      fixture.exported(plan, output)
      val measured = probeField(output.absolutePath, "bit_rate").toLong()

      withClue("measured $measured bps against a planned ${planned.bitsPerSecond}") {
        measured.toDouble() shouldBe (planned.bitsPerSecond.toDouble() plusOrMinus planned.bitsPerSecond * TOLERANCE)
      }
      output.delete()
    }

  @Test
  fun `writes an AAC stream near the audio bitrate the plan settled on`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()

      for (asked in listOf(Bitrate.kbps(96), Bitrate.kbps(256))) {
        val output = File.createTempFile("filmstrip-audio-bitrate", ".mp4").also { it.delete() }
        val composition = compositionOf { clip(MediaSource.ofPath(source.absolutePath)) }
        val plan = fixture.plannedRun(composition, ExportSpec(audioCodec = AudioCodec.Aac, audioBitrate = asked))
        val format = plan.output.audioFormat.shouldNotBeNull()
        val planned = plan.output.audioBitrate.shouldNotBeNull()
        planned shouldBe resolveAudioBitrate(plan.spec, AudioCodec.Aac, format, null)

        fixture.exported(plan, output)
        val measured = probeField(output.absolutePath, "bit_rate", streams = "a").toLong()

        withClue("measured $measured bps against a planned ${planned.bitsPerSecond}") {
          measured.toDouble() shouldBe (planned.bitsPerSecond.toDouble() plusOrMinus planned.bitsPerSecond * TOLERANCE)
        }
        output.delete()
      }
      source.delete()
    }

  @Test
  fun `streams progress while the encode runs`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-progress", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.long.absolutePath)) }
      val statuses =
        fixture.filmstrip
          .export(composition, ExportSpec(videoCodec = VideoCodec.H264), MediaSink.ofPath(output.absolutePath))
          .toList()

      val progress = statuses.filterIsInstance<ExportStatus.Progress>()
      withClue("expected more than one progress report, got ${progress.size}") { (progress.size > 1).shouldBeTrue() }
      progress.zipWithNext().forEach { (first, second) ->
        withClue("progress went backwards") { (second.fraction >= first.fraction).shouldBeTrue() }
      }
      progress.last().fraction shouldBe 1f
      statuses.last().shouldBeInstanceOf<ExportStatus.Success>()

      output.delete()
    }

  @Test
  fun `cancelling the collector leaves a readable file`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-cancel", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.long.absolutePath)) }

      withContext(Dispatchers.Default) {
        val flow =
          fixture.filmstrip.export(
            composition,
            ExportSpec(videoCodec = VideoCodec.H264),
            MediaSink.ofPath(output.absolutePath),
          )
        val encoding = CompletableDeferred<Unit>()
        val collector =
          launch {
            flow.collect { status ->
              if (status is ExportStatus.Progress && status.fraction > 0f) encoding.complete(Unit)
            }
          }

        withTimeoutOrNull(ENCODE_DEADLINE) { encoding.await() }
        withClue("the export finished before it could be cancelled") { collector.isActive.shouldBeTrue() }
        collector.cancelAndJoin()
      }

      withClue("nothing was written before the cancel") { (output.length() > 0).shouldBeTrue() }
      ffprobe(output.absolutePath).startsWith("1280x720") shouldBe true

      output.delete()
    }

  @Test
  fun `exports text without dropping it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-export", ".mp4").also { it.delete() }
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(fixture.landscape.absolutePath)) {
            trim(TimeRange.of(0.milliseconds, 500.milliseconds))
          }
          effects { textOverlay("caption") }
        }

      val verdict = fixture.filmstrip.plan(composition, ExportSpec(heightPx = 240))
      val plan = verdict.shouldBeInstanceOf<Verdict.Degraded>().plan
      plan.effectOrder.map { it.spec.id } shouldBe listOf(EffectIds.TEXT_OVERLAY)

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.reasons.joinToString { it.message })
      finished
        .shouldBeInstanceOf<ExportStatus.Success>()
        .adjustments
        .none { it.kind == AdjustmentKind.EffectDropped } shouldBe true

      output.delete()
    }

  @Test
  fun `reports a missing binary as a value`() =
    runTest(timeout = TIMEOUT) {
      val absent =
        Filmstrip {
          ffmpegBackend(FfmpegConfig(executablePath = "/nonexistent/ffmpeg"))
        }

      val result = absent.capabilities()
      val failure = result.shouldBeInstanceOf<CapabilitiesResult.Failure>()
      val error = failure.error.shouldBeInstanceOf<FilmstripError.ToolchainMissing>()
      error.tool shouldBe "ffmpeg"
      error.foundVersion shouldBe null
    }

  private suspend fun assertNewCodecExport(
    codec: VideoCodec,
    container: Container,
    probeName: String,
    noise: Int,
    accepted: (Double) -> ClosedFloatingPointRange<Double>,
  ) {
    if (!fixture.available()) return
    val capabilities =
      fixture.filmstrip
        .capabilities()
        .shouldBeInstanceOf<CapabilitiesResult.Success>()
        .capabilities
    if (capabilities.encoderFor(codec) == null) return
    val source = videoNoiseClip(noise)
    val output = File.createTempFile("filmstrip-$probeName", ".${container.fileExtension()}").also { it.delete() }
    val composition = compositionOf { clip(MediaSource.ofPath(source.absolutePath)) }
    val spec = ExportSpec(videoCodec = codec)

    val plan = fixture.plannedRun(composition, spec)
    plan.output.videoCodec shouldBe codec
    plan.output.container shouldBe container
    val planned = plan.output.bitrate.shouldNotBeNull()
    val spacing = plan.output.keyFrameSpacing.shouldNotBeNull()
    spacing shouldBe keyFrameIntervalOf(spec, plan.output.frameRate)

    fixture.exported(plan, output)

    probeField(output.absolutePath, "codec_name") shouldBe probeName
    val measured = probeEntries(output.absolutePath, "format=bit_rate").toLong()
    withClue("measured $measured bps against a planned ${planned.bitsPerSecond}") {
      (measured.toDouble() in accepted(planned.bitsPerSecond.toDouble())) shouldBe true
    }
    val keyFrames = keyFrameIndices(output)
    withClue("key frames at $keyFrames, planned every $spacing") {
      keyFrames.zipWithNext { from, to -> to - from }.max() shouldBe spacing
    }
    output.delete()
    source.delete()
  }

  private fun videoNoiseClip(noise: Int): File {
    val clip = File.createTempFile("filmstrip-video-noise", ".mp4").also { it.delete() }
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "color=c=gray:s=640x360:r=30:d=4,noise=alls=$noise:allf=t",
      "-c:v",
      "libx264",
      "-crf",
      "12",
      clip.path,
    ).inheritIO().start().waitFor() shouldBe 0
    return clip
  }

  private fun keyFrameIndices(file: File): List<Int> {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-show_entries",
        "packet=pts_time,flags",
        "-of",
        "csv=p=0",
        file.absolutePath,
      ).start()
    val packets =
      process
        .inputReader()
        .readLines()
        .filter { it.isNotBlank() }
        .map { it.substringBefore(',').trim().toDouble() to it.substringAfter(',').startsWith('K') }
        .sortedBy { it.first }
    process.waitFor()
    return packets.indices.filter { packets[it].second }
  }
}
