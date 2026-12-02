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

/**
 * The background half of a blurred letterbox, handed on in [pixelFormat], adding the tables it reads to [sidecars].
 *
 * The frame is scaled up until it covers the output and centre-cropped to that size, then blurred by [fill]'s
 * [blurPlan] through [SpatialBlurGraph], so the edge it holds is the crop's. The blur runs on sixteen bit 4:4:4 planes
 * of the frame's own matrix, where every plane blurs at one sigma. A frame with [hasAlpha] is blurred weighted by its
 * alpha, so its colour is premultiplied before the blur and divided by the blurred alpha after, and the cover that
 * comes out is opaque. A frame on a kept [transfer] grade is blurred the same way on its scaled SDR signal instead, so
 * it is the blur the SDR signal would take. A non-zero [Fill.Blurred.dim] darkens the result afterward, as a gain on
 * the color channels rather than an offset, so it never shifts hue.
 */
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

/**
 * What a clip's tail ends on, the arguments of [trailingNodes].
 */
internal class TrailingFrames(
  val frameRate: FrameRate,
  val pixelFormat: String,
  val slots: Long,
  val transfer: HdrTransfer? = null,
  val hasAlpha: Boolean = false,
)

/**
 * The blurred tail of a clip that leaves bars: a sharp copy of the frame placed at [rect], laid over a blurred copy
 * that covers the whole [outputSize]. Names its pads from [label] and writes the frame to [label].
 *
 * `tailNodes` writes a single chain, but this needs the frame twice, once for each copy, so [pending] is flushed
 * onto a pad of its own and fanned out with [FilterGraphBuilder.split] instead. The sharp copy lands on [grid], the
 * chroma grid of the chain both copies come from. The background adds the tables it reads to [sidecars]. On a kept HDR
 * grade a frame with alpha is blended over the cover in display light, and that blend adds its tables there too.
 */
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
    // On a kept grade a frame with alpha blends over its cover in display light, which needs both at the cover's size.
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

/**
 * Lays the sharp foreground over the blurred background at [x], [y], for a tail ending on [pixelFormat] on [grid].
 *
 * ffmpeg's `overlay` reads its first input as the base and its second as what is drawn on top, so
 * the blurred pad has to be listed before the sharp one wherever this is chained.
 */
internal fun overlayNodes(
  x: Int,
  y: Int,
  pixelFormat: String,
  grid: ChromaGrid,
): List<FilterNode> = listOf(overlayNode(pixelFormat, grid, "x" to x.toString(), "y" to y.toString()))

private const val COVER_FORMAT = "yuva444p16le"
private const val OPAQUE_COVER_FORMAT = "yuv444p16le"

// What a kept grade cover is held in once its alpha is dropped.
private const val OPAQUE_KEPT_FORMAT = "yuv420p10le"

// The luma and both chroma planes of COVER_FORMAT, with its alpha left out.
private const val COLOR_PLANES = 7

// Every plane of COVER_FORMAT, with its alpha.
private const val ALL_PLANES = 15
