package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.effects.hdrLightOver
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.anyClipHasAlpha

internal fun FilterGraphBuilder.flattenOntoFill(
  read: String,
  negotiated: ResolvedComposition,
  frameRate: FrameRate,
  pixelFormat: String,
  sidecars: MutableList<Sidecar>,
  lane: String = "",
): String {
  val background = "vbg$lane"
  chain(emptyList(), fillSourceNodes(negotiated, frameRate), background)

  val flattened = "vflat$lane"
  val transfer = negotiated.hdrTransfer
  if (transfer != null && negotiated.anyClipHasAlpha) {
    val clocked = "vbgclocked$lane"
    val laid = "vflatin$lane"
    val clock = "vflatclock$lane"
    val clear = "vflatclear$lane"
    split(read, listOf(laid, clock))
    chain(listOf(clock), listOf(FilterNode("lut", "a" to "0")), clear)
    chain(
      listOf(background, clear),
      listOf(overlayNode(pixelFormat, ChromaGrid.Subsampled, "shortest" to "1")),
      clocked,
    )
    lightOver(clocked, laid, flattened, transfer, sidecars)
    return restateGrade(flattened, "vflatgrade$lane", transfer)
  }
  chain(
    listOf(background, read),
    listOf(
      overlayNode(pixelFormat, ChromaGrid.Subsampled, "shortest" to "1"),
      FilterNode(
        "format",
        "pix_fmts" to pixelFormat,
      ),
    ),
    flattened,
  )
  return flattened
}

internal fun FilterGraphBuilder.lightOver(
  under: String,
  over: String,
  label: String,
  transfer: HdrTransfer,
  sidecars: MutableList<Sidecar>,
) {
  val merge = hdrLightOver(transfer)
  sidecars += merge.sidecars
  val color = "${label}color"
  val alpha = "${label}alpha"
  split(over, listOf(color, alpha))
  val underLight = "${label}under"
  val overLight = "${label}over"
  val mask = "${label}mask"
  chain(listOf(under), merge.under, underLight)
  chain(listOf(color), merge.over, overLight)
  chain(listOf(alpha), merge.mask, mask)
  chain(listOf(underLight, overLight, mask), listOf(merge.merge) + merge.merged, label)
}

internal fun lightOverFilterNames(transfer: HdrTransfer): Set<String> {
  val merge = hdrLightOver(transfer)
  return FilterFragment(chain = merge.under + merge.over + merge.mask + merge.merge + merge.merged).filterNames()
}

internal fun FilterGraphBuilder.overBlack(
  read: String,
  label: String,
  pixelFormat: String,
  grid: ChromaGrid,
): String {
  val base = "${label}blackIn"
  val top = "${label}top"
  split(read, listOf(base, top))
  val black = "${label}black"
  val opaqueBlack = FilterNode("lut", "y" to "16", "u" to "128", "v" to "128", "a" to "255")
  chain(listOf(base), listOf(opaqueBlack), black)
  val format = if (grid == ChromaGrid.Full) fullChromaFormat(pixelFormat) else pixelFormat
  val over = "${label}over"
  chain(listOf(black, top), listOf(overlayNode(pixelFormat, grid), FilterNode("format", "pix_fmts" to format)), over)
  return over
}

internal fun FilterGraphBuilder.restateGrade(
  read: String,
  label: String,
  transfer: HdrTransfer?,
): String {
  val nodes = gradeNodes(transfer)
  if (nodes.isEmpty()) return read

  chain(listOf(read), nodes, label)
  return label
}

internal fun gradeNodes(transfer: HdrTransfer?): List<FilterNode> {
  if (transfer == null) return emptyList()

  return listOf(
    FilterNode(
      "setparams",
      "color_primaries" to HDR_PRIMARIES,
      "color_trc" to transfer.ffmpegTag,
      "colorspace" to HDR_MATRIX,
    ),
  )
}

internal fun hdrPaintCodes(
  color: ArgbColor,
  transfer: HdrTransfer,
): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))

internal fun hdrPaintNodes(
  color: ArgbColor,
  transfer: HdrTransfer,
): List<FilterNode> {
  val (luma, cb, cr) = hdrPaintCodes(color, transfer)
  val alpha = color.alpha
  val paint =
    if (alpha == OPAQUE_ALPHA) {
      listOf(
        FilterNode("format", "pix_fmts" to HDR_PAINT_FORMAT),
        FilterNode("lutyuv", "y" to "$luma", "u" to "$cb", "v" to "$cr"),
      )
    } else {
      listOf(
        FilterNode("format", "pix_fmts" to HDR_PAINT_ALPHA_FORMAT),
        FilterNode(
          "lutyuv",
          "y" to "${luma shl SIXTEEN_BIT_SHIFT}",
          "u" to "${cb shl SIXTEEN_BIT_SHIFT}",
          "v" to "${cr shl SIXTEEN_BIT_SHIFT}",
          "a" to "${alpha * EIGHT_TO_SIXTEEN_BIT}",
        ),
      )
    }
  return paint + gradeNodes(transfer)
}

private fun fillSourceNodes(
  negotiated: ResolvedComposition,
  frameRate: FrameRate,
): List<FilterNode> {
  val size = "${negotiated.output.size.width}x${negotiated.output.size.height}"
  val rate = frameRate.ratioText
  val transfer =
    negotiated.hdrTransfer ?: return listOf(
      FilterNode("color", "c" to fillColor(negotiated.fill), "s" to size, "r" to rate),
    )

  return listOf(FilterNode("color", "s" to size, "r" to rate), FilterNode("trim", "end_frame" to "1")) +
    hdrPaintNodes(fillArgb(negotiated.fill), transfer) +
    FilterNode("loop", "loop" to "-1", "size" to "1")
}

private const val HDR_PAINT_FORMAT = "yuv420p10le"
private const val HDR_PAINT_ALPHA_FORMAT = "yuva420p16le"
private const val SIXTEEN_BIT_SHIFT = 6
private const val EIGHT_TO_SIXTEEN_BIT = 257
private const val OPAQUE_ALPHA = 0xFF
