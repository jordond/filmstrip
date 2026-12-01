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

// How far a measured stream may sit from the planned bitrate, as a fraction of it.
private const val TOLERANCE = 0.15

// What ffprobe names the MP4 and MOV demuxer they share.
private const val MP4_FORMAT = "mov,mp4,m4a,3gp,3g2,mj2"

/**
 * The end-to-end pass: real clips, a real ffmpeg, a real file, verified with ffprobe.
 *
 * Covers encoders, probing, codecs, progress and cancellation. The other export suites run the same pass by subject.
 */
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
      // Whether this holds depends on what the build carries, so the assertion reads the same
      // encoder table the probe reads rather than pinning the answer either way. The claim is about
      // the encoder an HDR export actually opens, which is the first ranked one for the codec a
      // kept grade is pinned to, so a build that carries a 10-bit encoder further down the ranking
      // is still expected to answer false.
      val reached =
        DEFAULT_HDR_LADDER.firstNotNullOfOrNull { codec -> video.firstOrNull { it.codec == codec } }
      val encodesHdr =
        FFMPEG_ENCODERS.values.flatten().any { it.name == reached?.encoderName && it.hdrPixelFormat != null }
      result.capabilities.supportsHdrEncoding shouldBe encodesHdr

      // The ranking is this backend's, so what capabilities() resolves is the table's order filtered
      // by what this build has, not whichever encoder answered the probe first.
      VideoCodec.entries.forEach { codec ->
        val ranked = codec.ffmpegEncoders().map { it.name }.filter { name -> video.any { it.encoderName == name } }
        result.capabilities.encoderFor(codec)?.encoderName shouldBe ranked.firstOrNull()
      }
    }

  // libx264 outruns h264_videotoolbox on this machine and hevc_videotoolbox outruns libx265, so the
  // two codecs resolve to opposite sides of the hardware flag. The tag matters as much as the
  // encoder: QuickTime refuses the hev1 an untagged HEVC stream is written as.
  @Test
  fun `encodes HEVC with the encoder the device ranked first`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-hevc", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.of(fixture.landscape.absolutePath)) }
      val spec = ExportSpec(heightPx = 240, videoCodec = VideoCodec.Hevc)

      val capabilities =
        fixture.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities
      val expected = capabilities.encoderFor(VideoCodec.Hevc).shouldNotBeNull().encoderName

      val statuses = fixture.filmstrip.export(composition, spec, MediaSink.of(output.absolutePath)).toList()
      val finished = statuses.last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("hevc aac") shouldBe true
      probeField(output.absolutePath, "codec_tag_string") shouldBe "hvc1"
      // ffmpeg writes the encoder it ran into the stream, so this is the file disagreeing with
      // capabilities() rather than the table being asked twice.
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
            MediaSource.of(fixture.landscape.absolutePath),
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

  // Bytes are written down and read as a file, so junk is refused the way a junk file is. Core's own
  // prober is consulted after this one and declines too, so the reported failure is the one that names why.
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
            MediaSource.of(fixture.landscape.absolutePath),
          ).shouldBeInstanceOf<ProbeResult.Failure>()
      failure.error.shouldBeInstanceOf<FilmstripError.ToolchainMissing>()
    }

  // The probe looks for libvpx before allowing VP9. Nothing else in the pipeline is VP9-aware, so the check is that a
  // whole export survives it. A build without libvpx gets the codec fallback the planner names, and that plan is
  // exported instead.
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
      val composition = compositionOf { clip(MediaSource.of(fixture.landscape.absolutePath)) }
      // Half of the fixture's 640x360, so nothing rounds and the only adjustment is the fallback, if any.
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
          .export(plan, MediaSink.of(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("${plan.output.videoCodec.toString().lowercase()} aac") shouldBe true

      output.delete()
    }

  // ALAC has never had a CodecKind of its own, so the written file's audio track reads back as one drift() cannot
  // name. Proving the export still succeeds is what keeps that gap from failing a file that matches the plan exactly.
  // A build without an ALAC encoder gets the codec fallback the planner names, and that plan is exported instead.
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
      val composition = compositionOf { clip(MediaSource.of(fixture.landscape.absolutePath)) }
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
          .export(plan, MediaSink.of(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      ffprobe(output.absolutePath).endsWith("h264 ${plan.output.audioCodec.toString().lowercase()}") shouldBe true

      output.delete()
    }

  // The long fixture is scaled up to 1080p by an effect, since a spec height never upscales. x264 runs average bitrate
  // under the -maxrate and -bufsize the plan's rate sets, so the stream lands near the rate rather than on it.
  @Test
  fun `writes a 1080p H264 stream near the bitrate the plan settled on`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available() || !fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-bitrate", ".mp4").also { it.delete() }
      val composition =
        compositionOf {
          clip(MediaSource.of(fixture.long.absolutePath)) {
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

  // Two asks far apart, so an encoder left on its own rate lands outside the tolerance of one of them. The source is
  // pink noise, since ffmpeg's AAC encoder spends no more than a simple tone needs and lands under a high ask.
  @Test
  fun `writes an AAC stream near the audio bitrate the plan settled on`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()

      for (asked in listOf(Bitrate.kbps(96), Bitrate.kbps(256))) {
        val output = File.createTempFile("filmstrip-audio-bitrate", ".mp4").also { it.delete() }
        val composition = compositionOf { clip(MediaSource.of(source.absolutePath)) }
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

  // Every sink is named .mkv, so a muxer picked by the name would write Matroska in all three. MP4 and MOV share a
  // format name and differ in the major brand.
  @Test
  fun `writes the container the plan names whatever the sink is called`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()
      val composition =
        compositionOf {
          clip(MediaSource.of(source.absolutePath)) {
            trim(TimeRange.of(0.milliseconds, 1_000.milliseconds))
          }
        }
      val cases =
        listOf(
          Triple(null, MP4_FORMAT, "isom"),
          Triple(Container.Mov, MP4_FORMAT, "qt"),
          Triple(Container.WebM, "matroska,webm", null),
        )

      for ((container, format, brand) in cases) {
        val output = File.createTempFile("filmstrip-container", ".mkv").also { it.delete() }
        val plan = fixture.plannedRun(composition, ExportSpec(heightPx = 120, container = container))
        plan.output.container shouldBe (container ?: Container.Mp4)

        fixture.exported(plan, output)

        withClue("$container") {
          // csv quotes a value holding commas.
          probeEntries(output.absolutePath, "format=format_name").trim('"') shouldBe format
          // WebM has no brand of its own, and ffmpeg copies the source's tag into its metadata.
          if (brand != null) probeEntries(output.absolutePath, "format_tags=major_brand").trim() shouldBe brand
        }
        if (container == Container.WebM) {
          probeField(output.absolutePath, "codec_name") shouldBe "vp9"
          probeField(output.absolutePath, "codec_name", streams = "a") shouldBe "opus"
        }
        output.delete()
      }
      source.delete()
    }

  @Test
  fun `refuses h264 in webm at plan`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()
      val composition = compositionOf { clip(MediaSource.of(source.absolutePath)) }

      val verdict =
        fixture.filmstrip.plan(composition, ExportSpec(videoCodec = VideoCodec.H264, container = Container.WebM))
      source.delete()

      verdict
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
        .shouldBeInstanceOf<FilmstripError.UnsupportedContainer>()
        .container shouldBe Container.WebM
    }

  private fun noiseClip(): File {
    val clip = File.createTempFile("filmstrip-noise", ".mp4").also { it.delete() }
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "color=c=gray:s=320x240:r=30:d=4",
      "-f",
      "lavfi",
      "-i",
      "anoisesrc=d=4:c=pink:r=48000",
      "-ac",
      "2",
      "-c:v",
      "libx264",
      "-c:a",
      "aac",
      "-b:a",
      "320k",
      clip.path,
    ).inheritIO().start().waitFor() shouldBe 0
    return clip
  }

  @Test
  fun `streams progress while the encode runs`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-progress", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.of(fixture.long.absolutePath)) }
      val statuses =
        fixture.filmstrip
          .export(composition, ExportSpec(videoCodec = VideoCodec.H264), MediaSink.of(output.absolutePath))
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

  // Cancelling the collector cancels the export. ffmpeg is asked to stop with `q` rather than
  // killed, so what it has written is a readable file rather than a truncated one.
  @Test
  fun `cancelling the collector leaves a readable file`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.long.isFile) return@runTest

      val output = File.createTempFile("filmstrip-cancel", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.of(fixture.long.absolutePath)) }

      withContext(Dispatchers.Default) {
        val flow =
          fixture.filmstrip.export(
            composition,
            ExportSpec(videoCodec = VideoCodec.H264),
            MediaSink.of(output.absolutePath),
          )
        val encoding = CompletableDeferred<Unit>()
        // Cancelled once a report carries encoded output rather than after a fixed wait. A runner
        // slow enough to still be starting ffmpeg at the deadline leaves a graceful stop nothing to
        // close, and the readable file this is about only exists once frames have reached the muxer.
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
          clip(MediaSource.of(fixture.landscape.absolutePath)) {
            trim(TimeRange.of(0.milliseconds, 500.milliseconds))
          }
          effects { textOverlay("caption") }
        }

      val verdict = fixture.filmstrip.plan(composition, ExportSpec(heightPx = 240))
      // Text is Approximate here, since its glyphs follow this machine's fonts, so the plan is degraded.
      val plan = verdict.shouldBeInstanceOf<Verdict.Degraded>().plan
      plan.effectOrder.map { it.spec.id } shouldBe listOf(EffectIds.TEXT_OVERLAY)

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.of(output.absolutePath))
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

  private fun probeStreamTag(
    path: String,
    tag: String,
  ): String = probeEntries(path, "stream_tags=$tag")

  private fun probeField(
    path: String,
    field: String,
    streams: String = "v",
  ): String = probeEntries(path, "stream=$field", streams)

  private fun probeEntries(
    path: String,
    entries: String,
    streams: String = "v",
  ): String {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-select_streams",
        streams,
        "-show_entries",
        entries,
        "-of",
        "csv=p=0",
        path,
      ).start()
    val output = process.inputReader().readText()
    process.waitFor()
    return output.trim()
  }
}
