package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.videoSlots

internal fun tailNodes(
  outputSize: Size,
  rect: PixelRect,
  padColor: String,
  frameRate: FrameRate,
  pixelFormat: String,
  slots: Long,
  grid: ChromaGrid,
): List<FilterNode> = placedNodes(rect, outputSize, padColor, grid) + trailingNodes(frameRate, pixelFormat, slots)

internal fun overlayNode(
  pixelFormat: String,
  grid: ChromaGrid,
  vararg arguments: Pair<String, String>,
): FilterNode =
  FilterNode("overlay", *arguments, "format" to overlayFormat(pixelFormat, grid), "alpha" to OVERLAY_ALPHA)

internal const val OVERLAY_ALPHA: String = "straight"

internal fun overlayFormat(
  pixelFormat: String,
  grid: ChromaGrid,
): String = if (grid == ChromaGrid.Subsampled && pixelFormat in EIGHT_BIT_420) "yuv420" else "auto"

internal fun FilterNode.onFrame(
  pixelFormat: String,
  grid: ChromaGrid,
): FilterNode {
  if (name.substringBefore('@') != "overlay") return this
  val format = overlayFormat(pixelFormat, grid)
  val placedOn = if (format == "yuv420") ChromaGrid.Subsampled else ChromaGrid.Full
  val placed =
    arguments.filter { it.key != "format" && it.key != "alpha" }.map { argument ->
      if (argument.key == "x" ||
        argument.key == "y"
      ) {
        FilterArgument(argument.key, placedOn.snap(argument.value))
      } else {
        argument
      }
    }
  return FilterNode(name, placed + FilterArgument("format", format) + FilterArgument("alpha", OVERLAY_ALPHA), fork)
}

private val EIGHT_BIT_420 = setOf("yuv420p", "yuva420p")

internal fun trailingNodes(
  frameRate: FrameRate,
  pixelFormat: String,
  slots: Long,
): List<FilterNode> =
  listOf(
    FilterNode("setsar", "r" to "1"),
    FilterNode("setpts", "expr" to "PTS+eq(PTS,PREV_INPTS)*ceil(${frameRate.periodText}/TB)"),
    FilterNode("fps", "fps" to frameRate.ratioText),
    FilterNode("tpad", "stop_mode" to "clone", "stop" to HELD_FRAMES.toString()),
    FilterNode("trim", "end_frame" to slots.toString()),
    FilterNode("setpts", "expr" to "PTS-STARTPTS"),
    FilterNode("format", "pix_fmts" to pixelFormat),
  )

private const val HELD_FRAMES = 2

internal fun alphaPixelFormat(pixelFormat: String): String =
  when (pixelFormat) {
    "yuv420p" -> "yuva420p"
    "yuv420p10le", "p010le" -> "yuva420p10le"
    else -> error("No alpha pixel format known for $pixelFormat.")
  }

internal fun ResolvedComposition.heldTailNodes(): List<FilterNode> {
  val tail = heldTail
  if (tail.isEmpty()) return emptyList()

  return listOf(
    FilterNode("tpad", "stop_mode" to "clone", "stop" to (tail.last - tail.first + 1).toString()),
    FilterNode("trim", "end_frame" to videoSlots.toString()),
  )
}
