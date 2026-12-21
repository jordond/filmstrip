package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.effects.spatial.SpatialBlurGraph
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.backgroundGain
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan

internal fun coverBlurNodes(
  outputSize: Size,
  fill: Fill.Blurred,
  pixelFormat: String,
  transfer: HdrTransfer? = null,
  sidecars: MutableList<Sidecar> = mutableListOf(),
  hasAlpha: Boolean = false,
): List<FilterNode> =
  buildList {
    val width = outputSize.width.toString()
    val height = outputSize.height.toString()
    add(FilterNode("scale", "w" to width, "h" to height, "force_original_aspect_ratio" to "increase"))
    add(exactCrop(width, height, "(in_w-out_w)/2", "(in_h-out_h)/2"))
    val plan = fill.blurPlan(outputSize)
    if (transfer != null) {
      val kept = SpatialBlurGraph.onKeptGrade(plan, outputSize, transfer, fill.backgroundGain, hasAlpha)
      addAll(kept.chain)
      sidecars += kept.sidecars
      if (hasAlpha) add(FilterNode("format", "pix_fmts" to OPAQUE_KEPT_FORMAT))
      add(FilterNode("format", "pix_fmts" to pixelFormat))
      return@buildList
    }
    if (hasAlpha) {
      add(FilterNode("format", "pix_fmts" to COVER_FORMAT))
      add(FilterNode("premultiply", "inplace" to "1"))
    }
    addAll(SpatialBlurGraph.boxedDown(plan, plan, outputSize, COVER_FORMAT))
    addAll(SpatialBlurGraph.blurredUp(plan, plan, outputSize, COVER_FORMAT, if (hasAlpha) ALL_PLANES else COLOR_PLANES))
    if (hasAlpha) {
      add(FilterNode("unpremultiply", "inplace" to "1"))
      add(FilterNode("format", "pix_fmts" to OPAQUE_COVER_FORMAT))
    }
    val gain = fill.backgroundGain
    if (gain != 1f) {
      add(FilterNode("colorchannelmixer", "rr" to gain.toString(), "gg" to gain.toString(), "bb" to gain.toString()))
    }
    add(FilterNode("format", "pix_fmts" to pixelFormat))
  }

internal class TrailingFrames(
  val frameRate: FrameRate,
  val pixelFormat: String,
  val slots: Long,
  val transfer: HdrTransfer? = null,
  val hasAlpha: Boolean = false,
)

internal fun FilterGraphBuilder.blurredTail(
  pad: String,
  pending: List<FilterNode>,
  fill: Fill.Blurred,
  rect: PixelRect,
  outputSize: Size,
  label: String,
  tail: TrailingFrames,
  grid: ChromaGrid,
  sidecars: MutableList<Sidecar>,
): String {
  val pre = "${label}pre"
  chain(listOf(pad), pending.ifEmpty { listOf(FilterNode("null")) }, pre)

  val background = "${label}bg"
  val foreground = "${label}fg"
  split(pre, listOf(background, foreground))

  val blurred = "${label}blur"
  chain(
    listOf(background),
    coverBlurNodes(outputSize, fill, tail.pixelFormat, tail.transfer, sidecars, tail.hasAlpha),
    blurred,
  )

  val sharp = "${label}sharp"
  chain(listOf(foreground), scaledInto(rect, outputSize), sharp)

  val (x, y) = rect.drawnAt(grid)
  val transfer = tail.transfer
  if (transfer != null && tail.hasAlpha) {
    val placed = "${label}placed"
    val size = "w" to outputSize.width.toString()
    val height = "h" to outputSize.height.toString()
    val at = arrayOf("x" to x.toString(), "y" to y.toString())
    chain(listOf(sharp), listOf(FilterNode("pad", size, height, *at, "color" to "black@0")), placed)
    val merged = "${label}merged"
    lightOver(blurred, placed, merged, transfer, sidecars)
    chain(listOf(merged), gradeNodes(transfer) + trailingNodes(tail.frameRate, tail.pixelFormat, tail.slots), label)
    return label
  }
  chain(
    listOf(blurred, sharp),
    overlayNodes(x, y, tail.pixelFormat, grid) + trailingNodes(tail.frameRate, tail.pixelFormat, tail.slots),
    label,
  )
  return label
}

internal fun overlayNodes(
  x: Int,
  y: Int,
  pixelFormat: String,
  grid: ChromaGrid,
): List<FilterNode> = listOf(overlayNode(pixelFormat, grid, "x" to x.toString(), "y" to y.toString()))

private const val COVER_FORMAT = "yuva444p16le"
private const val OPAQUE_COVER_FORMAT = "yuv444p16le"

private const val OPAQUE_KEPT_FORMAT = "yuv420p10le"

private const val COLOR_PLANES = 7

private const val ALL_PLANES = 15
