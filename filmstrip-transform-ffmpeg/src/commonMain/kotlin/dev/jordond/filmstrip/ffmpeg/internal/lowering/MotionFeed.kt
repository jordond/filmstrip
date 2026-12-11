package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.ffmpeg.internal.motion.RawFormat
import dev.jordond.filmstrip.ffmpeg.internal.process.GATEWAY_URL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.sourceRateOr
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class DecodedFrame(
  val pixelFormat: String? = null,
  val range: String? = null,
  val matrix: String? = null,
  val primaries: String? = null,
  val transfer: String? = null,
  val chromaLocation: String? = null,
) {
  fun tags(isFullRange: Boolean): List<FilterNode> {
    val arguments =
      listOfNotNull(
        (if (isFullRange) "pc" else range?.takeIf { it in RANGES })?.let { "range" to it },
        primaries?.takeIf { it in PRIMARIES }?.let { "color_primaries" to it },
        transfer?.takeIf { it in TRANSFERS }?.let { "color_trc" to it },
        matrix?.takeIf { it in MATRICES }?.let { "colorspace" to it },
        chromaLocation?.takeIf { it in CHROMA_LOCATIONS }?.let { "chroma_location" to it },
      )
    return if (arguments.isEmpty()) emptyList() else listOf(FilterNode("setparams", *arguments.toTypedArray()))
  }
}

internal class MotionFeed(
  val input: Int,
  val shutter: Duration,
  val format: RawFormat,
  val matrix: String?,
  val isFullRange: Boolean,
  val passes: List<MotionPass>,
  val end: Duration?,
  val prepares: List<FilterNode>,
  val sidecars: List<Sidecar>,
  val audioTrack: Int? = null,
  val opens: Duration? = null,
  val shownFrom: Duration = Duration.ZERO,
  val shownUntil: Duration = Duration.INFINITE,
) {
  val readsFrom: Duration? = opens?.let { it - MOTION_LEAD }?.takeIf { it > Duration.ZERO }

  fun graph(firstFrameOnly: Boolean = false): String {
    val window =
      listOfNotNull(
        readsFrom?.let { "start" to formatSeconds(it.seconds()) },
        end?.let { "end" to formatSeconds(it.seconds()) },
      )
    val cut =
      if (firstFrameOnly ||
        window.isEmpty()
      ) {
        emptyList()
      } else {
        listOf(FilterNode("trim", *window.toTypedArray()))
      }
    val nodes = cut + prepares + FilterNode("format", "pix_fmts" to format.name)
    return FilterGraphBuilder().apply { chain(listOf("0:v"), nodes, MOTION_PAD) }.build(MOTION_PAD)
  }

  fun hearing(audioTrack: Int): MotionFeed =
    MotionFeed(
      input,
      shutter,
      format,
      matrix,
      isFullRange,
      passes,
      end,
      prepares,
      sidecars,
      audioTrack,
      opens,
      shownFrom,
      shownUntil,
    )
}

internal class MotionPass(
  val opens: Duration,
  val clipStart: Duration,
  val shows: List<Duration>,
  val slack: Duration = Duration.ZERO,
)

internal fun ResolvedClip.motionPass(
  frameRate: FrameRate,
  opens: Duration = Duration.ZERO,
  shift: Duration = Duration.ZERO,
): MotionPass =
  MotionPass(
    opens = opens,
    clipStart = start + shift,
    shows =
      outputSlotsOf(span, frameRate).map { slot ->
        sourceTimeOfSlot(start, span.start, speed, slot, frameRate, runStart) + shift
      },
    slack = 1.seconds / sourceRateOr(frameRate) / 2,
  )

internal fun motionFeedNodes(
  tags: List<FilterNode>,
  index: Int,
): List<FilterNode> = tags + FilterNode("trim", "start" to motionOpensHolder(index))

internal fun InputSpec.motionArguments(url: String): List<String> {
  if (source !is InputSource.Moving) return emptyList()
  val direct = if (url.startsWith(GATEWAY_URL)) listOf("-seekable", "0", "-http_proxy", "") else emptyList()
  return listOf("-nofind_stream_info", "-f", MOTION_CONTAINER) + direct
}

internal fun Invocation.withMotionOpenings(
  graph: String,
  windowOpensAt: Duration,
): String =
  inputs.foldIndexed(graph) { index, text, input ->
    val feed = (input.source as? InputSource.Moving)?.feed ?: return@foldIndexed text
    val opens = seekOf(feed)?.takeUnless { it.keepsEarlierFrames }?.positionAt(windowOpensAt) ?: Duration.ZERO
    text.replace(motionOpensHolder(index), formatSeconds(opens.seconds()))
  }

internal fun Invocation.motionOpens(
  feed: MotionFeed,
  windowOpensAt: Duration,
): Duration = seekOf(feed)?.positionAt(windowOpensAt) ?: Duration.ZERO

internal fun Invocation.motionCommand(
  feed: MotionFeed,
  ffmpeg: String,
  path: String,
  resolvedSidecars: List<String>,
  previewAt: Duration?,
  firstFrameOnly: Boolean = false,
  resumesAt: Duration? = null,
): List<String> =
  buildList {
    add(ffmpeg)
    addAll(listOf("-hide_banner", "-loglevel", "error", "-nostats", "-nostdin"))
    val input = inputs[feed.input]
    if (resumesAt != null) {
      addAll(listOf("-copyts", "-start_at_zero", "-noaccurate_seek", "-ss", formatSeconds(resumesAt.seconds())))
    } else if (previewAt != null) {
      addAll(previewClockArguments())
      val position = motionOpens(feed, previewSeek(previewAt)) - MOTION_LEAD
      if (!firstFrameOnly && seekOf(feed) != null && position > Duration.ZERO) {
        if (seekOf(feed)?.keepsEarlierFrames == true) add("-noaccurate_seek")
        add("-ss")
        add(formatSeconds(position.seconds()))
      }
    }
    addAll(input.passArguments())
    addAll(input.decoderArguments())
    add("-i")
    add(path)
    add(GRAPH_FLAG)
    add(feed.graph(firstFrameOnly).withSidecars(feed.sidecars, resolvedSidecars))
    addAll(listOf("-map", "[$MOTION_PAD]", "-map_metadata", "-1", "-fps_mode", "passthrough"))
    if (firstFrameOnly) addAll(listOf("-frames:v", "1"))
    addAll(listOf("-enc_time_base", "filter", "-c:v", "rawvideo", "-f", MOTION_CONTAINER, "pipe:1"))
    feed.audioTrack
      ?.takeUnless {
        firstFrameOnly
      }?.let { addAll(listOf("-map", "0:a:$it", "-c:a", "copy", "-f", "null", "-")) }
  }

internal fun Invocation.motionResumesAt(feed: MotionFeed): Duration? =
  feed.readsFrom.takeIf { feed.audioTrack == null && seekOf(feed) == null }

private fun Invocation.seekOf(feed: MotionFeed): InputSeek? = seeks.firstOrNull { it.input == feed.input }

private fun motionOpensHolder(index: Int) = "<motion-opens-$index>"

internal const val MOTION_CONTAINER: String = "nut"

private const val MOTION_PAD = "moving"

private val MOTION_LEAD = SHUTTER_REACH + 50.milliseconds

private val RANGES = setOf("tv", "pc")
private val MATRICES =
  setOf("gbr", "bt709", "fcc", "bt470bg", "smpte170m", "smpte240m", "ycgco", "bt2020nc", "bt2020c")
private val PRIMARIES =
  setOf("bt709", "bt470m", "bt470bg", "smpte170m", "smpte240m", "film", "bt2020", "smpte428", "smpte431", "smpte432")
private val TRANSFERS =
  setOf(
    "bt709",
    "bt470m",
    "bt470bg",
    "smpte170m",
    "smpte240m",
    "linear",
    "iec61966-2-4",
    "iec61966-2-1",
    "bt2020-10",
    "bt2020-12",
    "smpte2084",
    "arib-std-b67",
  )
private val CHROMA_LOCATIONS = setOf("left", "center", "topleft", "top", "bottomleft", "bottom")
