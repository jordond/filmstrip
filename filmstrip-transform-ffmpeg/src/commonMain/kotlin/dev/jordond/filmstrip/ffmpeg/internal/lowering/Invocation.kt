package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.StillRepeat
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.process.PACKET_DROP_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal class InputSpec(
  val source: InputSource,
  val durationSeconds: Double? = null,
  val startSeconds: Double? = null,
  val loopFrameRate: FrameRate? = null,
  val repeat: StillRepeat = StillRepeat.Demuxer,
  val rebased: Boolean = false,
  val rebasedFrom: Duration = Duration.ZERO,
  val decoderThreads: Int? = null,
  val videoDecoder: String? = null,
  val delay: Duration = Duration.ZERO,
) {
  fun delayedBy(delay: Duration): InputSpec =
    InputSpec(
      source,
      durationSeconds,
      startSeconds,
      loopFrameRate,
      repeat,
      rebased,
      rebasedFrom,
      decoderThreads,
      videoDecoder,
      delay,
    )
}

internal sealed interface InputSource {
  class OfPath(
    val path: String,
    val description: String = path,
  ) : InputSource

  class OfPasses(
    val path: String,
    val description: String,
    val read: LoopedRead,
  ) : InputSource

  class OfImage(
    val image: ImageSource,
  ) : InputSource

  class Generated(
    val description: String,
  ) : InputSource

  class Live(
    val input: LiveInput,
    val origin: Duration,
  ) : InputSource

  class Moving(
    val feed: MotionFeed,
  ) : InputSource
}

internal class InputSeek(
  val input: Int,
  val base: Duration,
  val speed: SpeedSteps? = null,
  val clipStart: Duration = Duration.ZERO,
  val keepsEarlierFrames: Boolean = speed != null && speed.constantFactor != 1.0,
)

internal class Invocation(
  val inputs: List<InputSpec>,
  val filterGraph: String,
  val videoLabel: String?,
  val audioLabel: String?,
  val output: OutputFormat,
  val videoEncoder: String?,
  val duration: Duration,
  val copy: Boolean = false,
  val hdrTransfer: HdrTransfer? = null,
  val previewColor: List<FilterNode> = emptyList(),
  val seeks: List<InputSeek> = emptyList(),
  val videoSlots: Long? = null,
  val copyVideoPackets: Int? = null,
  val copyAudioTrack: Int? = null,
  val heldTail: LongRange = LongRange.EMPTY,
  val sidecars: List<Sidecar> = emptyList(),
  val liveForm: Invocation? = null,
  val liveFallback: String? = null,
)

internal fun Invocation.resolvedGraph(
  resolvedSidecars: List<String>,
  windowOpensAt: Duration = Duration.ZERO,
): String {
  check(resolvedSidecars.size == sidecars.size) {
    "The graph reads ${sidecars.size} sidecars and ${resolvedSidecars.size} paths were resolved."
  }
  val clocked =
    filterGraph
      .replace(WINDOW_CLOCK, formatSeconds(windowOpensAt.toDouble(DurationUnit.SECONDS)))
      .withLiveStarts(inputs, windowOpensAt)
  return withMotionOpenings(clocked, windowOpensAt).withSidecars(sidecars, resolvedSidecars)
}

internal fun String.withSidecars(
  sidecars: List<Sidecar>,
  resolvedSidecars: List<String>,
): String {
  if (sidecars.isEmpty()) return this
  val paths =
    sidecars.mapIndexed { index, sidecar -> sidecar.placeholder to escapeFilterValue(resolvedSidecars[index]) }.toMap()

  return Regex(paths.keys.joinToString("|") { Regex.escape(it) }).replace(this) { paths.getValue(it.value) }
}

internal fun Invocation.arguments(
  toolchain: Toolchain,
  config: FfmpegConfig,
  resolvedInputs: List<String>,
  resolvedSidecars: List<String>,
  outputPath: String,
): List<String> =
  buildList {
    val extra = extraArguments(config)
    add(toolchain.ffmpeg)
    add("-hide_banner")
    add("-loglevel")
    add("error")
    add("-nostats")
    add("-progress")
    add("pipe:1")
    add("-stats_period")
    add("0.25")
    add("-y")

    inputs.forEachIndexed { index, input ->
      if (input.source is InputSource.Generated) {
        add("-f")
        add("lavfi")
      }
      addAll(input.loopArguments())
      addAll(input.passArguments())
      addAll(input.orientationArguments())
      addAll(input.decoderArguments())
      addAll(input.liveArguments())
      addAll(input.motionArguments(resolvedInputs[index]))
      addAll(input.delayArguments())
      input.startSeconds?.let {
        add("-ss")
        add(formatSeconds(it))
      }
      input.durationSeconds?.let {
        add("-t")
        add(formatSeconds(it))
      }
      add("-i")
      add(resolvedInputs[index])
    }

    if (copy) {
      add("-map")
      add("0:v?")
      copyAudioTrack?.let {
        add("-map")
        add("0:a:$it")
      }
      add("-c")
      add("copy")
      copyVideoPackets?.let {
        add("-bsf:v")
        add("$PACKET_DROP_FILTER=drop=gte(n\\,$it)")
      }
    } else {
      add(GRAPH_FLAG)
      add(resolvedGraph(resolvedSidecars))

      videoLabel?.let {
        add("-map")
        add("[$it]")
      } ?: add("-vn")

      audioLabel?.let {
        add("-map")
        add("[$it]")
      } ?: add("-an")

      if (videoLabel != null) addAll(videoArguments(extra.x265Params))
      if (audioLabel != null) addAll(audioArguments())
    }

    config.threads?.let {
      add("-threads")
      add(it.toString())
    }

    add("-f")
    add(output.container.muxerName)
    if (output.container != Container.WebM) {
      add("-movflags")
      add("+faststart")
    }

    addAll(extra.tail)
    add(outputPath)
  }

internal fun List<String>.readingGraphFrom(scratch: Scratch): List<String> {
  val flag = indices.firstOrNull { this[it] == GRAPH_FLAG && getOrNull(it - 1) != "-i" } ?: return this
  val path = scratch.write(this[flag + 1].encodeToByteArray(), GRAPH_EXTENSION)
  return take(flag) + GRAPH_FILE_FLAG + path + drop(flag + 2)
}

internal fun InputSpec.loopArguments(): List<String> =
  loopFrameRate
    ?.let { rate ->
      buildList {
        if (repeat == StillRepeat.Demuxer) addAll(listOf("-loop", "1"))
        addAll(listOf("-framerate", rate.ratioText))
      }
    }.orEmpty()

internal fun InputSpec.passArguments(): List<String> =
  if (source is InputSource.OfPasses) listOf("-seek_timestamp", "1", "-f", "concat", "-safe", "0") else emptyList()

internal fun InputSpec.delayArguments(): List<String> =
  if (delay == Duration.ZERO) emptyList() else listOf("-itsoffset", "${delay.seconds()}")

internal fun InputSpec.orientationArguments(): List<String> =
  if (source is InputSource.OfImage) listOf("-noautorotate") else emptyList()

internal fun InputSpec.decoderArguments(): List<String> =
  videoDecoder?.let { listOf("-c:v", it) }.orEmpty() +
    decoderThreads?.let { listOf("-threads", it.toString()) }.orEmpty()

private fun Invocation.videoArguments(callerX265Params: List<String>): List<String> =
  buildList {
    val name = videoEncoder ?: error("The plan named no encoder for ${output.videoCodec}.")
    val encoder = ffmpegEncoderNamed(name)
    val hdrPixelFormat = hdrPixelFormatFor(name, hdrTransfer)
    add("-c:v")
    add(name)
    add("-pix_fmt")
    add(writtenPixelFormat(hdrPixelFormat))
    encoder?.speedArguments()?.let(::addAll)
    if (output.videoCodec == VideoCodec.Hevc) {
      add("-tag:v")
      add("hvc1")
    }
    if (hdrPixelFormat != null) {
      val transfer = checkNotNull(hdrTransfer).ffmpegTag
      encoder?.hdrProfile?.let {
        add("-profile:v")
        add(it)
      }
      add("-color_primaries")
      add(HDR_PRIMARIES)
      add("-colorspace")
      add(HDR_MATRIX)
      add("-color_trc")
      add(transfer)
    }
    if (hdrPixelFormat == null) {
      encoder?.profile?.let {
        add("-profile:v")
        add(it)
      }
    }
    if (name == "libx265") {
      x265Params().takeIf { it.isNotEmpty() }?.let {
        add(X265_PARAMS_FLAG)
        add((callerX265Params + it).joinToString(":"))
      }
    }
    val bitrate = checkNotNull(output.bitrate) { "The planner settles a bitrate on every transcode." }.bitsPerSecond
    addAll(rateArguments(encoder, bitrate))
    output.keyFrameSpacing?.let { addAll(keyFrameArguments(name, it)) }
  }

internal fun FfmpegEncoder.speedArguments(): List<String> =
  preset?.let { listOf("-preset", it) }.orEmpty() + encodeArguments

internal fun rateArguments(
  encoder: FfmpegEncoder?,
  bitrate: Long,
): List<String> =
  buildList {
    add("-b:v")
    add(bitrate.toString())
    if (encoder?.takesMaxrate != false) {
      add("-maxrate")
      add((bitrate * MAXRATE_NUMERATOR / MAXRATE_DENOMINATOR).toString())
    }
    add("-bufsize")
    add((bitrate * BUFSIZE_FACTOR).toString())
  }

internal fun keyFrameArguments(
  encoder: String,
  spacing: Int,
): List<String> =
  buildList {
    add("-g")
    add(spacing.toString())
    add("-keyint_min")
    add(spacing.toString())
    if (encoder == "libx264") {
      add("-sc_threshold")
      add("0")
    }
  }

private val Container.muxerName: String
  get() =
    when (this) {
      Container.Mp4 -> "mp4"
      Container.Mov -> "mov"
      Container.WebM -> "webm"
    }

private fun Invocation.audioArguments(): List<String> =
  buildList {
    val format = output.audioFormat ?: return@buildList
    add("-c:a")
    add(output.audioCodec.ffmpegAudioEncoder()?.name ?: error("The plan named no encoder for ${output.audioCodec}."))
    output.audioBitrate?.let { bitrate ->
      add("-b:a")
      add(bitrate.bitsPerSecond.toString())
    }
    add("-ar")
    add(format.sampleRate.toString())
    add("-ac")
    add(format.channelCount.toString())
  }

internal fun Duration.seconds(): Double = toDouble(DurationUnit.SECONDS)

internal fun formatSeconds(value: Double): String {
  val micros = (value * MICROS_PER_SECOND).toLong().coerceAtLeast(0L)
  val whole = micros / MICROS_PER_SECOND.toLong()
  val fraction = micros % MICROS_PER_SECOND.toLong()
  return "$whole." + fraction.toString().padStart(MICRO_DIGITS, '0')
}

internal const val GRAPH_FLAG = "-filter_complex"
private const val GRAPH_FILE_FLAG = "-/filter_complex"
private const val GRAPH_EXTENSION = "filtergraph"
private const val MICROS_PER_SECOND = 1_000_000.0
private const val MICRO_DIGITS = 6
private const val MAXRATE_NUMERATOR = 3L
private const val MAXRATE_DENOMINATOR = 2L
private const val BUFSIZE_FACTOR = 2L
