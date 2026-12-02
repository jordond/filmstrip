package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.sourceOffsetAt
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal const val PREVIEW_PIXEL_FORMAT: String = "rgba"

internal const val PREVIEW_CHANNELS: Int = 4

internal enum class PreviewPixels(
  val format: String,
  val bytesPerPixel: Int,
) {
  Rgba(PREVIEW_PIXEL_FORMAT, PREVIEW_CHANNELS),

  TenBitCodes("yuv444p10le", TEN_BIT_CODE_BYTES),
}

private const val TEN_BIT_CODE_BYTES = 6

internal const val PREVIEW_SINK: String = "pipe:1"

internal fun Invocation.previewArguments(
  toolchain: Toolchain,
  config: FfmpegConfig,
  resolvedInputs: List<String>,
  resolvedSidecars: List<String>,
  at: Duration,
  frames: PreviewFrames = previewFrames(at),
  pixels: PreviewPixels = PreviewPixels.Rgba,
): List<String> =
  buildList {
    add(toolchain.ffmpeg)
    add("-hide_banner")
    add("-loglevel")
    add("error")
    add("-nostats")
    add("-nostdin")
    if (inputs.none { it.source is InputSource.OfPasses }) {
      add("-copyts")
      add("-start_at_zero")
    }

    addAll(previewInputArguments(resolvedInputs, at))
    addAll(previewMapArguments(resolvedSidecars, previewSeek(at)))

    frames.rendered?.let { rendered ->
      add("-frames:v")
      add(rendered.toString())
    }

    addAll(previewSinkArguments(config, pixels))
  }

private fun Invocation.previewInputArguments(
  resolvedInputs: List<String>,
  at: Duration,
): List<String> =
  buildList {
    val opening = previewSeek(at)
    val sourceOpening = sourceOffsetAt(opening, seekSpeed)
    val seek = seekBase?.plus(sourceOpening)?.positiveSeconds()
    val branchOffset = opening.positiveSeconds()
    inputs.forEachIndexed { index, input ->
      if (index == 0 && seek != null) {
        if (!copy && seekKeepsEarlierFrames) add("-noaccurate_seek")
        add("-ss")
        add(formatSeconds(seek))
      }
      if (branchOffset != null && input.rebased) {
        add("-itsoffset")
        add(formatSeconds(branchOffset))
      }
      if (input.source is InputSource.Generated) {
        add("-f")
        add("lavfi")
      }
      addAll(input.loopArguments())
      addAll(input.passArguments())
      addAll(input.orientationArguments())
      addAll(input.decoderArguments())
      addAll(input.liveArguments())
      val windowed = index == 0 && seekBase != null
      val length =
        input.durationSeconds?.let { if (windowed) it - sourceOpening.toDouble(DurationUnit.SECONDS) else it }
      length?.let {
        add("-t")
        add(formatSeconds(it))
      }
      add("-i")
      add(resolvedInputs[index])
    }
  }

private fun Invocation.previewMapArguments(
  resolvedSidecars: List<String>,
  windowOpensAt: Duration,
): List<String> =
  buildList {
    if (copy) {
      add("-map")
      add("0:v:0")
      if (previewColor.isNotEmpty()) {
        add("-vf")
        add(previewColor.render())
      }
      add("-s")
      add("${output.size.width}x${output.size.height}")
    } else {
      val out = checkNotNull(videoLabel) { NO_VIDEO_TO_PREVIEW }
      val written = writtenPixelFormat(hdrPixelFormatFor(videoEncoder, hdrTransfer))
      val shown = listOf(FilterNode("format", "pix_fmts" to written)) + previewColor
      add(GRAPH_FLAG)
      add(resolvedGraph(resolvedSidecars, windowOpensAt) + ";[$out]${shown.render()}[$PREVIEW_SHOWN]")

      audioLabel?.let {
        add("-map")
        add("[$it]")
        add("-f")
        add("null")
        add("-")
      }

      add("-map")
      add("[$PREVIEW_SHOWN]")
    }
  }

private fun previewSinkArguments(
  config: FfmpegConfig,
  pixels: PreviewPixels,
): List<String> =
  buildList {
    add("-an")
    add("-f")
    add("rawvideo")
    add("-pix_fmt")
    add(pixels.format)
    add("-fps_mode")
    add("passthrough")

    config.threads?.let {
      add("-threads")
      add(it.toString())
    }

    add(PREVIEW_SINK)
  }

internal fun Invocation.previewFrameBytes(pixels: PreviewPixels): Int =
  output.size.width * output.size.height * pixels.bytesPerPixel

private fun Duration.positiveSeconds(): Double? = toDouble(DurationUnit.SECONDS).takeIf { it > 0.0 }

private const val PREVIEW_SHOWN = "vshown"

private const val NO_VIDEO_TO_PREVIEW =
  "The plan writes no video track, so there is nothing for a preview to pump."
