package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_BITRATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class FfmpegX265NarrowFrameMediaTest {
  private val runtime = FfmpegRuntime.unshared(FfmpegConfig())
  private val fixture = FfmpegExportFixture()

  @Test
  fun `libx265 writes an SDR frame at a width it crashes on`() =
    runTest(timeout = TIMEOUT) {
      assertWritten("color=c=0x$FLAT:s=${NARROW.width}x${NARROW.height}:r=30:d=1,format=yuv420p", hdrTransfer = null)
    }

  @Test
  fun `libx265 writes a kept HDR grade at a width it crashes on`() =
    runTest(timeout = TIMEOUT) {
      assertWritten(
        "color=c=0x$FLAT:s=${NARROW.width}x${NARROW.height}:r=30:d=1,format=yuv420p10le," +
          "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc:range=tv",
        HdrTransfer.Pq,
      )
    }

  @Test
  fun `a caller's x265-params leave the HDR10 keys on the stream libx265 writes`() =
    runTest(timeout = TIMEOUT) {
      val toolchain = runtime.toolchain().shouldBeInstanceOf<ToolchainResult.Available>().toolchain
      if (!toolchain.hasEncoder("libx265")) return@runTest assertPlannedWithoutLibx265()

      val source =
        "color=c=0x$FLAT:s=${WIDE.width}x${WIDE.height}:r=30:d=1,format=yuv420p10le," +
          "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc:range=tv"
      val encoded = File.createTempFile("filmstrip-x265-extra", ".mp4")
      try {
        val config = FfmpegConfig(extraArgs = listOf("-x265-params", "crf=$CALLER_CRF"))
        run(
          encodeOf(
            source,
            WIDE,
            HdrTransfer.Pq,
          ).arguments(toolchain, config, listOf(source), emptyList(), encoded.absolutePath),
        )

        val options =
          encoded
            .readBytes()
            .toString(Charsets.ISO_8859_1)
            .substringAfter("options:")
            .split(" ")
        withClue("libx265 ran with $options") {
          options shouldContain "crf=$CALLER_CRF.0"
          options shouldContain "hdr10"
          options shouldContain "repeat-headers"
        }
      } finally {
        encoded.delete()
      }
    }

  private suspend fun assertWritten(
    source: String,
    hdrTransfer: HdrTransfer?,
  ) {
    val toolchain = runtime.toolchain().shouldBeInstanceOf<ToolchainResult.Available>().toolchain
    if (!toolchain.hasEncoder("libx265")) return assertPlannedWithoutLibx265()

    val encoded = File.createTempFile("filmstrip-x265-narrow", ".mp4")
    val lossless = File.createTempFile("filmstrip-x265-narrow", ".mkv")
    try {
      val encode =
        encodeOf(source, NARROW, hdrTransfer)
          .arguments(toolchain, FfmpegConfig(), listOf(source), emptyList(), encoded.absolutePath)
      run(encode)
      val copy = listOf(toolchain.ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", source, "-c:v", "ffv1")
      run(copy + lossless.absolutePath)

      val centre = NARROW.width / 2 to NARROW.height / 2
      val read = tenBitCodesAt(encoded, centre)
      val expected = tenBitCodesAt(lossless, centre)
      withClue("read ${read.toList()}, expected ${expected.toList()}") {
        read.indices.all { abs(read[it] - expected[it]) <= CODE_TOLERANCE }.shouldBeTrue()
      }
    } finally {
      encoded.delete()
      lossless.delete()
    }
  }

  private fun encodeOf(
    source: String,
    size: Size,
    hdrTransfer: HdrTransfer?,
  ): Invocation =
    Invocation(
      inputs = listOf(InputSpec(InputSource.Generated(source))),
      filterGraph = "[0:v]null[v]",
      videoLabel = "v",
      audioLabel = null,
      output =
        OutputFormat(
          size = size,
          videoCodec = VideoCodec.Hevc,
          audioCodec = AudioCodec.None,
          bitrate = COLOR_READ_BITRATE,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      videoEncoder = "libx265",
      duration = 1.seconds,
      hdrTransfer = hdrTransfer,
    )

  private suspend fun assertPlannedWithoutLibx265() {
    withClue("the fixtures are absent") { fixture.available().shouldBeTrue() }
    val source = MediaSource.ofPath(fixture.landscape.absolutePath)
    val spec = ExportSpec(heightPx = 180, videoCodec = VideoCodec.Hevc)
    val capabilities =
      fixture.filmstrip
        .capabilities()
        .shouldBeInstanceOf<CapabilitiesResult.Success>()
        .capabilities

    val lowering = fixture.plannedLowering(compositionOf { clip(source) }, spec, listOf(source))

    if (capabilities.encoderFor(VideoCodec.Hevc) != null) {
      lowering.verdict
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.output.videoCodec shouldBe VideoCodec.Hevc
    } else {
      val degraded = lowering.verdict.shouldBeInstanceOf<Verdict.Degraded>()
      val fallback = degraded.adjustments.single { it.kind == AdjustmentKind.CodecFallback }
      fallback.requested shouldBe VideoCodec.Hevc.toString()
      fallback.resolved shouldBe
        degraded.plan.output.videoCodec
          .toString()
    }
    lowering.graph
      .shouldNotBeNull()
      .videoEncoder shouldNotBe "libx265"
  }

  private suspend fun run(command: List<String>) {
    val errors = StringBuilder()
    val exit = runtime.stream(command, onStdout = {}, onStderr = { errors.appendLine(it) })
    withClue("ffmpeg exited $exit: $errors") { exit shouldBe 0 }
  }

  private companion object {
    val NARROW = Size(42, 42)
    const val FLAT = "30C030"

    val WIDE = Size(128, 72)
    const val CALLER_CRF = 30
  }
}
