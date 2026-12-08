package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSeek
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PreviewPixels
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPixelFormatFor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedReadOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewFrameBytes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewLanding
import dev.jordond.filmstrip.ffmpeg.internal.lowering.writtenPixelFormat
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class PreviewInvocationTest {
  @Test
  fun `runs the export's filter graph byte for byte and ends it on the format the export writes`() {
    val invocation = graphed()

    val exported = invocation.arguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), "/out.mp4")
    val previewed = invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), 400.milliseconds)

    val written = exported.after("-pix_fmt")
    previewed.after("-filter_complex") shouldBe
      "${exported.after("-filter_complex")};[v]format=pix_fmts=$written[vshown]"
  }

  @Test
  fun `ends a kept grade on the 10-bit format the export writes`() {
    val invocation = graphed(hdrTransfer = HdrTransfer.Pq, encoder = "libx265")

    val exported = invocation.arguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), "/out.mp4")
    val previewed = invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)

    val written = exported.after("-pix_fmt")
    written shouldBe hdrPixelFormatFor("libx265", HdrTransfer.Pq)
    previewed.after("-filter_complex") shouldEndWith ";[v]format=pix_fmts=$written[vshown]"
  }

  @Test
  fun `moves a kept SD colour after the format the export writes`() {
    val color = FilterNode("colorspace", "all" to "bt709")
    val previewed =
      graphed(previewColor = listOf(color))
        .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)

    previewed.after("-filter_complex") shouldEndWith
      ";[v]format=pix_fmts=${writtenPixelFormat(null)},colorspace=all=bt709[vshown]"
  }

  @Test
  fun `seeks the first input before opening it`() {
    val previewed = previewArgumentsFor(400.milliseconds)

    previewed.indexOf("-ss") shouldBe previewed.indexOf("-i") - 2
    previewed.after("-ss") shouldBe "0.900000"
  }

  @Test
  fun `keeps the source timestamps in front of the graph`() {
    previewArgumentsFor(400.milliseconds) shouldContain "-copyts"
    previewArgumentsFor(400.milliseconds) shouldContain "-start_at_zero"
  }

  @Test
  fun `leaves a list of passes on the list's own clock`() {
    val read =
      loopedReadOf(LOOPED, listOf(true, true), 2.seconds, PassListing.whole(Duration.ZERO, Duration.ZERO).read(null))
    val looped = graphed(seekBase = null, source = InputSource.OfPasses(LOOPED, LOOPED, read))

    val previewed = looped.previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)

    previewed shouldNotContain "-copyts"
    previewed shouldNotContain "-start_at_zero"
    previewed shouldContainInOrder listOf("-seek_timestamp", "1", "-f", "concat", "-safe", "0", "-i")
    val plain = graphed(seekBase = null).previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)
    plain shouldContain "-start_at_zero"
  }

  @Test
  fun `opens an untrimmed clip without a seek at all`() {
    graphed(seekBase = Duration.ZERO)
      .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)
      .shouldNotContain("-ss")
  }

  @Test
  fun `seeks each input a window opens inside by the time the window is into its clip`() {
    val two =
      Invocation(
        inputs =
          listOf(
            InputSpec(InputSource.OfPath("/fixtures/a.mp4")),
            InputSpec(InputSource.OfPath("/fixtures/b.mp4")),
          ),
        filterGraph = "[0:v][1:v]concat=n=2:v=1:a=0[v]",
        videoLabel = "v",
        audioLabel = null,
        output = OUTPUT,
        videoEncoder = "libx264",
        duration = 2.seconds,
        seeks =
          listOf(
            InputSeek(0, 1.seconds, clipStart = Duration.ZERO),
            InputSeek(1, 3.seconds, clipStart = 500.milliseconds),
          ),
      )

    val arguments =
      two.previewArguments(
        TOOLCHAIN,
        FfmpegConfig(),
        listOf("/fixtures/a.mp4", "/fixtures/b.mp4"),
        emptyList(),
        ROUNDS_UP,
      )

    arguments.allAfter("-ss") shouldBe
      listOf(secondsOf(1.seconds + slotOf(ROUNDS_UP)), secondsOf(3.seconds + slotOf(ROUNDS_UP) - 500.milliseconds))
  }

  @Test
  fun `opens a trimmed clip at the source time its trim starts on`() {
    previewArgumentsFor(Duration.ZERO).after("-ss") shouldBe "0.500000"
  }

  @Test
  fun `runs unseeked when the graph cannot be windowed`() {
    graphed(seekBase = null)
      .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), 400.milliseconds)
      .shouldNotContain("-ss")
  }

  @Test
  fun `carries a rebased branch to the scrub rather than seeking it`() {
    val previewed =
      overlaid().previewArguments(
        TOOLCHAIN,
        FfmpegConfig(),
        OVERLAY_INPUTS,
        emptyList(),
        400.milliseconds,
      )

    previewed.allAfter("-ss") shouldBe listOf("0.900000")
    previewed.allAfter("-itsoffset") shouldBe listOf("0.400000")
    val offset = previewed.indexOf("-itsoffset")
    withClue(previewed.toString()) {
      (offset > previewed.indexOf("-i") && offset < previewed.lastIndexOf("-i")) shouldBe true
    }
  }

  @Test
  fun `seeks and moves a branch onto the slot a scrub lands on`() {
    listOf(ROUNDS_DOWN, ROUNDS_UP).forEach { at ->
      val landing = slotOf(at)
      val previewed = overlaid().previewArguments(TOOLCHAIN, FfmpegConfig(), OVERLAY_INPUTS, emptyList(), at)

      previewed.after("-ss") shouldBe secondsOf(SEEK_BASE + landing)
      previewed.after("-itsoffset") shouldBe secondsOf(landing)
    }
  }

  @Test
  fun `lands a windowed preview on the slot and an unwindowed one at the head`() {
    listOf(ROUNDS_DOWN, ROUNDS_UP, 400.milliseconds).forEach { at ->
      graphed().previewLanding(at) shouldBe slotOf(at)
    }
    graphed(seekBase = null).previewLanding(ROUNDS_UP) shouldBe Duration.ZERO
  }

  @Test
  fun `shortens a copied window by the slot the scrub lands on`() {
    val previewed =
      copied(
        window = 1.seconds,
      ).previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), ROUNDS_UP)

    previewed.after("-t") shouldBe secondsOf(1.seconds - slotOf(ROUNDS_UP))
  }

  @Test
  fun `seeks and shortens through the source a scrub at speed reaches`() {
    listOf(0.7, 1.5).forEach { speed ->
      val previewed =
        copied(window = 3.seconds, seekSpeed = speed)
          .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), ROUNDS_UP)

      val reached = sourceLengthOf(slotOf(ROUNDS_UP), speed)
      previewed.after("-ss") shouldBe secondsOf(reached)
      previewed.after("-t") shouldBe secondsOf(3.seconds - reached)
    }
  }

  @Test
  fun `moves a rebased branch by the composition time a scrub at speed lands on`() {
    val previewed =
      overlaid(seekSpeed = 0.7).previewArguments(TOOLCHAIN, FfmpegConfig(), OVERLAY_INPUTS, emptyList(), ROUNDS_UP)

    previewed.after("-itsoffset") shouldBe secondsOf(slotOf(ROUNDS_UP))
    previewed.after("-ss") shouldBe secondsOf(SEEK_BASE + sourceLengthOf(slotOf(ROUNDS_UP), 0.7))
  }

  @Test
  fun `only a clip at speed opens on the sync sample ahead of the seek`() {
    val atSpeed =
      overlaid(seekSpeed = 0.7).previewArguments(TOOLCHAIN, FfmpegConfig(), OVERLAY_INPUTS, emptyList(), ROUNDS_UP)
    atSpeed[atSpeed.indexOf("-ss") - 1] shouldBe "-noaccurate_seek"

    previewArgumentsFor(ROUNDS_UP) shouldNotContain "-noaccurate_seek"
    copied(window = 3.seconds, seekSpeed = 0.7)
      .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), ROUNDS_UP) shouldNotContain "-noaccurate_seek"
  }

  @Test
  fun `stops a windowed preview on the last slot the video covers`() {
    listOf(ROUNDS_DOWN, ROUNDS_UP).forEach { at ->
      val previewed = previewArgumentsFor(at)

      previewed.after("-frames:v") shouldBe (VIDEO_SLOTS - outputSlotOf(at, FrameRate.of(RATE))).toString()
      withClue(previewed.toString()) { (previewed.indexOf("-frames:v") > previewed.lastIndexOf("-map")) shouldBe true }
    }
  }

  @Test
  fun `leaves a preview read from the head to the graph's own cut`() {
    graphed(seekBase = null)
      .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), ROUNDS_UP)
      .shouldNotContain("-frames:v")
  }

  @Test
  fun `leaves a branch that is not rebased at its own start`() {
    val previewed =
      overlaid(rebased = false)
        .previewArguments(TOOLCHAIN, FfmpegConfig(), OVERLAY_INPUTS, emptyList(), 400.milliseconds)

    previewed.shouldNotContain("-itsoffset")
  }

  @Test
  fun `offsets no branch for a preview opening at the head`() {
    overlaid()
      .previewArguments(TOOLCHAIN, FfmpegConfig(), OVERLAY_INPUTS, emptyList(), Duration.ZERO)
      .shouldNotContain("-itsoffset")
  }

  @Test
  fun `writes raw RGBA frames to the pipe rather than a file`() {
    val previewed = previewArgumentsFor(Duration.ZERO)

    previewed.allAfter("-f").last() shouldBe "rawvideo"
    previewed.last() shouldBe "pipe:1"
    previewed.after("-pix_fmt") shouldBe "rgba"
    previewed.after("-fps_mode") shouldBe "passthrough"
  }

  @Test
  fun `carries none of the export's own output flags`() {
    val previewed = previewArgumentsFor(Duration.ZERO)

    previewed.shouldNotContain("-progress")
    previewed.shouldNotContain("-movflags")
    previewed.shouldNotContain("-c:v")
    previewed.shouldNotContain("-vsync")
  }

  @Test
  fun `maps the audio branch into a muxer that writes nothing`() {
    val previewed = previewArgumentsFor(Duration.ZERO)

    previewed.allAfter("-map") shouldBe listOf("[a]", "[vshown]")
    previewed.allAfter("-f") shouldBe listOf("null", "rawvideo")
  }

  @Test
  fun `maps the source stream directly for a copy`() {
    val previewed = copied().previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), Duration.ZERO)

    previewed.after("-map") shouldBe "0:v:0"
    previewed.after("-s") shouldBe "${OUTPUT.size.width}x${OUTPUT.size.height}"
    previewed.shouldNotContain("-filter_complex")
  }

  @Test
  fun `swaps a sidecar's placeholder for the escaped path the pump wrote it to`() {
    val sidecar = Sidecar(CUBE.encodeToByteArray(), "cube")
    val invocation =
      Invocation(
        inputs = listOf(InputSpec(InputSource.OfPath("/fixtures/a.mp4"))),
        filterGraph = "[0:v]lut3d=file=${sidecar.placeholder}[v]",
        videoLabel = "v",
        audioLabel = null,
        output = OUTPUT,
        videoEncoder = "libx264",
        duration = 1.seconds,
        seeks = listOf(InputSeek(0, Duration.ZERO)),
        sidecars = listOf(sidecar),
      )

    invocation
      .previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, listOf(SIDECAR_PATH), Duration.ZERO)
      .after("-filter_complex")
      .substringBefore(";") shouldBe "[0:v]lut3d=file=/scratch/grade\\\\:1/asset0.cube[v]"
  }

  @Test
  fun `reads four bytes a pixel off the pipe`() {
    graphed().previewFrameBytes(PreviewPixels.Rgba) shouldBe
      OUTPUT.size.width * OUTPUT.size.height * RGBA_BYTES_PER_PIXEL
  }

  @Test
  fun `ten-bit codes come off the pipe as three planes of two bytes a sample`() {
    val previewed =
      graphed().previewArguments(
        TOOLCHAIN,
        FfmpegConfig(),
        INPUTS,
        emptyList(),
        Duration.ZERO,
        pixels = PreviewPixels.TenBitCodes,
      )

    previewed[previewed.indexOf("-pix_fmt") + 1] shouldBe "yuv444p10le"
    graphed().previewFrameBytes(PreviewPixels.TenBitCodes) shouldBe OUTPUT.size.width * OUTPUT.size.height * 3 * 2
  }

  private fun previewArgumentsFor(at: Duration): List<String> =
    graphed().previewArguments(TOOLCHAIN, FfmpegConfig(), INPUTS, emptyList(), at)

  private fun List<String>.after(flag: String): String = this[indexOf(flag) + 1]

  private fun List<String>.allAfter(flag: String): List<String> =
    withIndex().filter { it.value == flag }.map { this[it.index + 1] }

  private fun graphed(
    seekBase: Duration? = SEEK_BASE,
    hdrTransfer: HdrTransfer? = null,
    encoder: String = "libx264",
    previewColor: List<FilterNode> = emptyList(),
    source: InputSource = InputSource.OfPath("/fixtures/a.mp4"),
  ): Invocation =
    Invocation(
      inputs = listOf(InputSpec(source)),
      filterGraph = "[0:v]trim=start=0.500000:end=1.500000[v];[0:a]anull[a]",
      videoLabel = "v",
      audioLabel = "a",
      output = OUTPUT,
      videoEncoder = encoder,
      duration = 1.seconds,
      hdrTransfer = hdrTransfer,
      previewColor = previewColor,
      seeks = listOfNotNull(seekBase?.let { InputSeek(0, it) }),
      videoSlots = VIDEO_SLOTS,
    )

  private fun overlaid(
    rebased: Boolean = true,
    seekSpeed: Double = 1.0,
  ): Invocation =
    Invocation(
      inputs =
        listOf(
          InputSpec(InputSource.OfPath("/fixtures/a.mp4")),
          InputSpec(
            source = InputSource.OfImage(ImageSource.ofPath("/fixtures/logo.png")),
            durationSeconds = 1.0,
            loopFrameRate = FrameRate.of(30),
            rebased = rebased,
          ),
        ),
      filterGraph = "[0:v]trim=start=0.500000:end=1.500000[v0];[1:v]setpts=expr=PTS-STARTPTS[a0];[v0][a0]overlay[v]",
      videoLabel = "v",
      audioLabel = null,
      output = OUTPUT,
      videoEncoder = "libx264",
      duration = 1.seconds,
      seeks = listOf(InputSeek(0, SEEK_BASE, steadySpeedSteps(seekSpeed, Duration.INFINITE))),
    )

  private fun slotOf(at: Duration): Duration = outputSlotTime(outputSlotOf(at, FrameRate.of(RATE)), FrameRate.of(RATE))

  private fun secondsOf(time: Duration): String = formatSeconds(time.toDouble(DurationUnit.SECONDS))

  private fun copied(
    window: Duration? = null,
    seekSpeed: Double = 1.0,
  ): Invocation =
    Invocation(
      inputs =
        listOf(
          InputSpec(InputSource.OfPath("/fixtures/a.mp4"), durationSeconds = window?.toDouble(DurationUnit.SECONDS)),
        ),
      filterGraph = "",
      videoLabel = null,
      audioLabel = null,
      output = OUTPUT,
      videoEncoder = null,
      duration = 1.seconds,
      copy = true,
      seeks = listOf(InputSeek(0, Duration.ZERO, steadySpeedSteps(seekSpeed, Duration.INFINITE))),
    )

  private companion object {
    val INPUTS = listOf("/fixtures/a.mp4")
    const val LOOPED = "/fixtures/a.mp4"
    val OVERLAY_INPUTS = listOf("/fixtures/a.mp4", "/fixtures/logo.png")

    const val RATE = 30

    val VIDEO_SLOTS = outputSlotOf(1.seconds, FrameRate.of(RATE))

    val SEEK_BASE = 500.milliseconds

    val ROUNDS_DOWN = 510.milliseconds
    val ROUNDS_UP = 525.milliseconds

    const val CUBE = "LUT_3D_SIZE 2"

    const val SIDECAR_PATH = "/scratch/grade:1/asset0.cube"

    const val RGBA_BYTES_PER_PIXEL = 4

    val OUTPUT = PREVIEW_OUTPUT
    val TOOLCHAIN = PREVIEW_TOOLCHAIN
  }
}
