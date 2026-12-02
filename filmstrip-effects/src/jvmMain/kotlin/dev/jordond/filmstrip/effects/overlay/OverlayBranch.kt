package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.AuxTimeline
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.DurationUnit

internal class OpacityPlanes(
  val planar: String,
  val packed: String,
)

internal fun opacityNodes(
  frames: List<SampledFrame>,
  rate: FrameRate,
  planes: OpacityPlanes,
): List<FilterNode> {
  val opacity = frames.runsOf { opacityValue(it.frame) }
  if (opacity.held) return heldOpacityNodes(opacity.runs.single().value, enable = null)

  val clock = branchFrameClock(rate)
  val common =
    frames
      .groupingBy { opacityValue(it.frame) }
      .eachCount()
      .maxBy { it.value }
      .takeIf { it.value > 1 }
      ?.key
  val moving = frames.runsOf { if (opacityValue(it.frame) == common) OFF else ON }
  val resting = frames.runsOf { if (opacityValue(it.frame) == common) ON else OFF }
  val fade =
    buildList {
      add(FilterArgument("r", "r(X,Y)"))
      add(FilterArgument("g", "g(X,Y)"))
      add(FilterArgument("b", "b(X,Y)"))
      add(FilterArgument("a", "alpha(X,Y)*(${opacity.on(branchPlaneClock(rate))})"))
      if (common != null) add(FilterArgument("enable", moving.on(clock)))
    }
  return listOf(
    FilterNode("format", "pix_fmts" to planes.planar),
    FilterNode("geq", fade),
    FilterNode("format", "pix_fmts" to planes.packed),
  ) + common?.let { heldOpacityNodes(it, enable = resting.on(clock)) }.orEmpty()
}

private fun heldOpacityNodes(
  value: String,
  enable: String?,
): List<FilterNode> {
  if (value.toFloat() >= 1f) return emptyList()
  val arguments = listOfNotNull(FilterArgument("aa", value), enable?.let { FilterArgument("enable", it) })
  return listOf(FilterNode("colorchannelmixer", arguments))
}

private const val ON = "1"
private const val OFF = "0"

internal fun stillOpacityNodes(opacity: Float): List<FilterNode> =
  if (opacity < 1f) listOf(FilterNode("colorchannelmixer", "aa" to opacity.toString())) else emptyList()

internal fun cellNodes(
  flipbook: Flipbook,
  frames: List<SampledFrame>?,
  rate: FrameRate,
  span: TimeRange,
  format: String,
): List<FilterNode> {
  val x = frames?.runsOf { checkNotNull(it.cell).left.toString() } ?: heldAt(flipbook.cells.first().left)
  val y = frames?.runsOf { checkNotNull(it.cell).top.toString() } ?: heldAt(flipbook.cells.first().top)
  val clock = branchFrameClock(rate)
  val slots = outputSlotsOf(span, rate).let { it.last - it.first + 1 }
  return listOf(
    FilterNode("loop", "loop" to (slots + 1).toString(), "size" to "1"),
    FilterNode("format", "pix_fmts" to format),
    FilterNode(
      "crop",
      "w" to flipbook.cell.width.toString(),
      "h" to flipbook.cell.height.toString(),
      "x" to x.on(clock),
      "y" to y.on(clock),
    ),
  )
}

internal fun sheetFits(
  shown: Size,
  bytesPerTexel: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
): Boolean {
  val bytes = picturePeakBytes(shown.width.toLong() * shown.height * bytesPerTexel, band = 0, made = 0)
  return bytes != null && bytes <= ceiling
}

internal const val FFMPEG_FRAME_LIMIT: Long = Int.MAX_VALUE.toLong() / 8

internal const val FRAME_LIMIT_PADDING: Long = 128

internal fun sheetWithinFrameLimit(
  shown: Size,
  limit: Long = FFMPEG_FRAME_LIMIT,
): Boolean = (shown.width + FRAME_LIMIT_PADDING) * (shown.height + FRAME_LIMIT_PADDING) < limit

internal fun sheetPastFrameLimit(shown: Size): String =
  "The ${shown.width}x${shown.height} sprite sheet is past ffmpeg's frame size limit, so ffmpeg cannot open it. " +
    "Split it into a smaller sheet."

internal fun sheetTooLargeToDraw(
  shown: Size,
  bytesPerTexel: Int,
  ceiling: Long,
): String =
  "The ${shown.width}x${shown.height} sprite sheet is too large to draw. ffmpeg holds it as one frame of " +
    "$bytesPerTexel bytes a texel, and a frame may hold $ceiling bytes at most."

internal fun scaleNode(
  width: FrameRuns,
  height: FrameRuns,
  rate: FrameRate?,
): FilterNode {
  val clock = rate?.let(::branchFrameClock).orEmpty()
  return FilterNode(
    "scale",
    buildList {
      add(FilterArgument("w", width.on(clock)))
      add(FilterArgument("h", height.on(clock)))
      if (!width.held || !height.held) add(FilterArgument("eval", "frame"))
    },
  )
}

internal fun heldAt(value: Int): FrameRuns = FrameRuns(listOf(FrameRun(0, value.toString())))

internal fun PlacedPicture.windowGate(
  drawnRange: TimeRange,
  span: TimeRange,
  rate: FrameRate?,
): FilterNode? {
  if (effect.visibleDuring == null) return null
  val end = drawnRange.endExclusive ?: return null

  val open = "gte(t,${branchSeconds(drawnRange.start, span, rate)})*lt(t,${branchSeconds(end, span, rate)})"
  return FilterNode("colorchannelmixer", "aa" to "0", "enable" to "not($open)")
}

internal fun Attributes.auxTimeline(): AuxTimeline? {
  val rate = frameRate ?: return null
  val length = span.duration ?: return null

  return AuxTimeline(rate, length)
}

internal fun frameIndexAt(
  time: Duration,
  span: TimeRange,
  rate: FrameRate,
): Int {
  val landed = outputSlotOf(time, rate)
  val atOrAfter = if (outputSlotTime(landed, rate) < time.inWholeMicroseconds.microseconds) landed + 1 else landed
  return (atOrAfter - outputSlotOf(span.start, rate)).coerceAtLeast(0).toInt()
}

private fun branchSeconds(
  time: Duration,
  span: TimeRange,
  rate: FrameRate?,
): String =
  if (rate == null) {
    (time - span.start).toDouble(DurationUnit.SECONDS).toString()
  } else {
    ((frameIndexAt(time, span, rate) - HALF_FRAME) * rate.denominator / rate.numerator).toString()
  }

private const val HALF_FRAME = 0.5
