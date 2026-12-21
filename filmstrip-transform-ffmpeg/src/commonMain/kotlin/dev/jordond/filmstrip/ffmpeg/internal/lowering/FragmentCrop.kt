package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.FilterCrop
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.fullChromaFormat

internal fun FilterGraphBuilder.cropped(
  read: String,
  fragment: FilterFragment,
  crop: FilterCrop,
  label: String,
  grid: ChromaGrid,
  pixelFormat: String,
  auxPads: (auxInputs: List<AuxInput>, label: String) -> List<String>,
): String {
  val base = "${label}base"
  val region = "${label}crop"
  split(read, listOf(base, region))

  val cut =
    FilterNode(
      "crop",
      "w" to crop.width,
      "h" to crop.height,
      "x" to grid.snap(crop.x ?: "(in_w-out_w)/2"),
      "y" to grid.snap(crop.y ?: "(in_h-out_h)/2"),
      "exact" to if (crop.exact) "1" else "0",
    )

  val worked = "${label}fx"
  val merge = fragment.merge
  if (merge == null) {
    chain(listOf(region), listOf(cut) + fragment.chain + fragment.post, worked)
  } else {
    val prepared = "${label}pre".also { chain(listOf(region), listOf(cut) + fragment.chain, it) }
    val merged = merge.onFrame(pixelFormat, grid.after(fragment.chain))
    chain(listOf(prepared) + auxPads(fragment.auxInputs, label), listOf(merged) + fragment.post, worked)
  }

  val at = arrayOf("x" to grid.snap(crop.x ?: "(W-w)/2"), "y" to grid.snap(crop.y ?: "(H-h)/2"))

  val withAlpha = alphaPixelFormat(pixelFormat).let { if (grid == ChromaGrid.Full) fullChromaFormat(it) else it }
  val laid = "${label}lay"
  val stamp = "${label}stamp"
  val flipped = "${label}flip"
  val cleared = "${label}clear"
  split(worked, listOf(laid, "${stamp}in"))
  chain(listOf("${stamp}in"), listOf(FilterNode("format", "pix_fmts" to pixelFormat)), stamp)
  chain(listOf(base), listOf(FilterNode("format", "pix_fmts" to withAlpha), FLIP_ALPHA), flipped)
  chain(listOf(flipped, stamp), listOf(overlayNode(pixelFormat, grid, *at), FLIP_ALPHA), cleared)
  chain(listOf(cleared, laid), listOf(overlayNode(pixelFormat, grid, *at)), label)
  return label
}

private val FLIP_ALPHA = FilterNode("negate", "components" to "a")
