@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.YcbcrEvaluator
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.pictureCodesFor
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.heif.HeifAlpha
import dev.jordond.filmstrip.picture.heif.HeifCanvasFill
import dev.jordond.filmstrip.picture.heif.HeifCodec
import dev.jordond.filmstrip.picture.heif.HeifCodedImage
import dev.jordond.filmstrip.picture.heif.HeifGrid
import dev.jordond.filmstrip.picture.heif.HeifGridRead
import dev.jordond.filmstrip.picture.heif.HeifOverlay
import dev.jordond.filmstrip.picture.heif.HeifOverlayRead
import dev.jordond.filmstrip.picture.heif.assemblyFrameBudget
import dev.jordond.filmstrip.picture.heif.heifAlpha
import dev.jordond.filmstrip.picture.heif.heifCodedImages
import dev.jordond.filmstrip.picture.heif.heifPrimaryExtent
import dev.jordond.filmstrip.picture.heif.heifPrimaryGrid
import dev.jordond.filmstrip.picture.heif.heifPrimaryItem
import dev.jordond.filmstrip.picture.heif.heifPrimaryOverlay
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.picture.upsampledChroma
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.get
import kotlin.math.roundToInt

internal suspend fun heicPicture(bytes: ByteArray): OverlayDecode? {
  val coding = pictureYcbcrCoding(bytes)?.takeIf { it.codec == CodecKind.Hevc } ?: return null
  val primary = heifPrimaryItem(bytes) ?: return null
  val layout =
    when (val read = layoutOf(bytes, primary)) {
      null -> return null
      is HeicLayout.Refused -> return OverlayDecode.Refused(read.reason)
      is HeicLayout.Read -> read
    }
  val alpha = heifAlpha(bytes)
  alpha?.refusal?.let { return OverlayDecode.Refused(it) }
  val alphaLayout = alpha?.let { alphaLayoutOf(it, layout.canvas) }
  if (alphaLayout is HeicLayout.Refused) return OverlayDecode.Refused(alphaLayout.reason)
  val layers = listOfNotNull(layout, alphaLayout as? HeicLayout.Read)
  val items = layers.flatMap { layer -> layer.cells.map { it.item } }.distinct()
  val coded = heifCodedImages(bytes, items) ?: return null
  if (coded.any { it.codec != HeifCodec.Hevc }) return null
  coding.refusal?.let { return OverlayDecode.Refused(it) }
  val tooLarge =
    layers.firstNotNullOfOrNull { gridTotalRefusal(it.cells.map { cell -> cell.itemSize }, it.canvas) }
      ?: layers.firstNotNullOfOrNull { overBudget(it, layout.canvas) }
  if (tooLarge != null) return OverlayDecode.Refused(tooLarge)

  val color = pictureColor(bytes)
  val fill = layout.fill?.let { pictureCodesFor(it.red, it.green, it.blue, color) }
  val canvas = Canvas(layout.canvas, fill, layout.fill?.alpha)
  val reduced = ArrayList<Degradation>()
  val evaluators = HashMap<Boolean, YcbcrEvaluator>()
  val evaluatorFor: ((Boolean) -> YcbcrEvaluator)? =
    if (coding.colorKnown) {
      { range -> evaluators.getOrPut(range) { coding.reading.evaluator(coding.depthOrEight(), range) } }
    } else {
      null
    }
  val outcome =
    decodeLayers(coded, layout, alphaLayout as? HeicLayout.Read, alpha, canvas, coding, evaluatorFor, reduced)
  if (outcome != null) return outcome
  if (alpha?.premultiplied == true) canvas.straighten()
  val crop = pictureCropOf(bytes)?.takeUnless { it.keepsAll(layout.canvas) }
  if (crop != null && !crop.liesWithin(layout.canvas)) return OverlayDecode.Refused(crop.refusalFor(layout.canvas))
  val kept = crop?.size ?: layout.canvas
  val samples = if (crop == null) canvas.rgba else canvas.cropped(crop.left, crop.top, crop.size)
  val (size, upright) = pictureOrientationOf(bytes).laidOut(kept, samples)
  val limits = reduced.distinctBy { it.reason }
  return OverlayDecode.Decoded(OverlayPicture(OverlaySource.Samples(upright), size, color, limits))
}

private fun YcbcrCoding.depthOrEight(): Int = bitDepth ?: EIGHT_BITS

private fun overBudget(
  layer: HeicLayout.Read,
  canvas: Size,
): String? = heicTileRefusal(layer.cells.map { it.itemSize }, canvas)

private class Cell(
  val item: Long,
  val x: Int,
  val y: Int,
  val left: Int,
  val top: Int,
  val size: Size,
  val itemSize: Size,
)

private sealed interface HeicLayout {
  class Read(
    val canvas: Size,
    val cells: List<Cell>,
    val fill: HeifCanvasFill? = null,
  ) : HeicLayout

  class Refused(
    val reason: String,
  ) : HeicLayout
}

private fun layoutOf(
  bytes: ByteArray,
  primary: Long,
): HeicLayout? {
  heifPrimaryGrid(bytes)?.let { read ->
    return when (read) {
      is HeifGridRead.Read -> gridLayout(read.grid)
      is HeifGridRead.Refused -> HeicLayout.Refused(read.reason)
    }
  }
  heifPrimaryOverlay(bytes)?.let { read ->
    return when (read) {
      is HeifOverlayRead.Read -> overlayLayout(read.overlay)
      is HeifOverlayRead.Refused -> HeicLayout.Refused(read.reason)
    }
  }
  val extent = heifPrimaryExtent(bytes) ?: return null
  return HeicLayout.Read(extent, listOf(Cell(primary, 0, 0, 0, 0, extent, extent)))
}

private fun alphaLayoutOf(
  alpha: HeifAlpha,
  canvas: Size,
): HeicLayout =
  when {
    alpha.grid != null -> {
      gridLayout(alpha.grid!!)
    }
    alpha.overlay != null -> {
      val overlay = alpha.overlay!!
      if (overlay.fillShown) HeicLayout.Refused(BROWSER_HEIC_ALPHA_FILL_UNREAD) else overlayLayout(overlay)
    }
    else -> {
      HeicLayout.Read(canvas, listOf(Cell(alpha.item, 0, 0, 0, 0, canvas, canvas)))
    }
  }

private fun gridLayout(grid: HeifGrid): HeicLayout.Read {
  val first = grid.tileSizes.first()
  val cells =
    grid.tiles.mapIndexedNotNull { index, tile ->
      val x = (index % grid.columns) * first.width
      val y = (index / grid.columns) * first.height
      val width = minOf(first.width, grid.size.width - x)
      val height = minOf(first.height, grid.size.height - y)
      if (width <= 0 || height <= 0) null else Cell(tile, x, y, 0, 0, Size(width, height), grid.tileSizes[index])
    }
  return HeicLayout.Read(grid.size, cells)
}

private fun overlayLayout(overlay: HeifOverlay): HeicLayout.Read =
  HeicLayout.Read(
    overlay.size,
    overlay.shown.map { Cell(it.input.item, it.x, it.y, it.left, it.top, it.size, it.input.size) },
    overlay.fill.takeIf { overlay.fillShown },
  )

private class Canvas(
  val size: Size,
  fill: IntArray?,
  fillAlpha: Int?,
) {
  val rgba = ShortArray(size.width * size.height * TEXELS)

  init {
    for (texel in 0 until size.width * size.height) {
      val at = texel * TEXELS
      for (channel in 0 until RGB) rgba[at + channel] = (fill?.get(channel) ?: 0).toShort()
      rgba[at + ALPHA] = (fillAlpha ?: TOP_SAMPLE).toShort()
    }
  }

  fun straighten() {
    for (texel in 0 until size.width * size.height) {
      val at = texel * TEXELS
      val alpha = (rgba[at + ALPHA].toInt() and TOP_SAMPLE).toDouble() / TOP_SAMPLE
      if (alpha <= 0.0) continue
      for (channel in 0 until RGB) {
        val value = (rgba[at + channel].toInt() and TOP_SAMPLE) / alpha
        rgba[at + channel] = value.coerceAtMost(TOP_SAMPLE.toDouble()).roundToInt().toShort()
      }
    }
  }

  fun cropped(
    left: Int,
    top: Int,
    to: Size,
  ): ShortArray {
    val cut = ShortArray(to.width * to.height * TEXELS)
    for (row in 0 until to.height) {
      val from = ((top + row) * size.width + left) * TEXELS
      rgba.copyInto(cut, row * to.width * TEXELS, from, from + to.width * TEXELS)
    }
    return cut
  }
}

private class Tile(
  val width: Int,
  val height: Int,
  val samples: ShortArray,
)

private fun Canvas.blit(
  tile: Tile,
  cell: Cell,
  channels: IntRange,
) {
  for (row in 0 until cell.size.height) {
    if (cell.top + row >= tile.height) break
    for (column in 0 until cell.size.width) {
      if (cell.left + column >= tile.width) break
      val from = ((cell.top + row) * tile.width + cell.left + column) * TEXELS
      val to = ((cell.y + row) * size.width + cell.x + column) * TEXELS
      for (channel in channels) rgba[to + channel] = tile.samples[from + channel]
    }
  }
}

private suspend fun decodeLayers(
  coded: List<HeifCodedImage>,
  layout: HeicLayout.Read,
  alphaLayout: HeicLayout.Read?,
  alpha: HeifAlpha?,
  canvas: Canvas,
  coding: YcbcrCoding,
  evaluatorFor: ((Boolean) -> YcbcrEvaluator)?,
  reduced: MutableList<Degradation>,
): OverlayDecode? {
  val byItem = coded.associateBy { it.item }
  val primaryCells = layout.cells.groupBy { it.item }
  val alphaCells = alphaLayout?.cells?.groupBy { it.item }.orEmpty()
  val runs = coded.groupBy { it.configuration.toList() }.values
  var failure: OverlayDecode? = null
  for (run in runs) {
    val items = run.map { byItem.getValue(it.item) }
    val result =
      decodeRun(items) { image, frame ->
        primaryCells[image.item]?.let { cells ->
          val size = cells.first().itemSize
          frame.requireWithin(size, assemblyFrameBudget(canvas.size), TILE_CONVERSION_TEXEL_BYTES)
          val tile = rgbTile(frame, size, coding, evaluatorFor, reduced) ?: return@decodeRun false
          for (cell in cells) canvas.blit(tile, cell, 0 until RGB)
        }
        alphaCells[image.item]?.let { cells ->
          frame.requireWithin(cells.first().itemSize, assemblyFrameBudget(canvas.size), TILE_CONVERSION_TEXEL_BYTES)
          val tile = alphaTile(frame, cells.first().itemSize, alpha ?: return@decodeRun false) ?: return@decodeRun false
          for (cell in cells) canvas.blit(tile, cell, ALPHA..ALPHA)
        }
        true
      }
    failure = failure ?: result
    if (failure != null) break
  }
  return failure
}

private suspend fun rgbTile(
  frame: DecodedFrame,
  item: Size,
  coding: YcbcrCoding,
  evaluatorFor: ((Boolean) -> YcbcrEvaluator)?,
  reduced: MutableList<Degradation>,
): Tile? {
  val planes = if (evaluatorFor != null) frame.planes() else null
  if (planes != null && evaluatorFor != null) {
    val evaluator = evaluatorFor(plainRange(frame, coding.codestream?.fullRange ?: false, coding.fullRange))
    val width = minOf(planes.width, item.width)
    val height = minOf(planes.height, item.height)
    val blue = upsampledChroma(planes.blue, planes.chromaWidth, planes.chromaHeight, planes.width, planes.height)
    val red = upsampledChroma(planes.red, planes.chromaWidth, planes.chromaHeight, planes.width, planes.height)
    val samples = ShortArray(width * height * TEXELS)
    val rgb = DoubleArray(RGB)
    for (row in 0 until height) {
      for (column in 0 until width) {
        val source = row * planes.width + column
        evaluator.rgb(planes.luma[source], blue[source], red[source], rgb)
        val texel = (row * width + column) * TEXELS
        for (channel in 0 until RGB) samples[texel + channel] = (rgb[channel] * TOP_SAMPLE).roundToInt().toShort()
        samples[texel + ALPHA] = TOP_SAMPLE.toShort()
      }
    }
    return Tile(width, height, samples)
  }
  if (frame.format != null && evaluatorFor != null) return null
  val rgba = convertedRgba(frame) ?: return null
  reduced += if (coding.depthOrEight() > EIGHT_BITS) BROWSER_HEVC_OPAQUE_DEEP_FRAME else BROWSER_HEVC_CONVERTED
  val width = minOf(frame.visibleRect.width, item.width)
  val height = minOf(frame.visibleRect.height, item.height)
  val samples = ShortArray(width * height * TEXELS)
  for (row in 0 until height) {
    for (column in 0 until width) {
      val from = (row * frame.visibleRect.width + column) * TEXELS
      val to = (row * width + column) * TEXELS
      for (channel in 0 until TEXELS) {
        samples[to + channel] = ((rgba[from + channel].toInt() and BYTE_MASK) * EIGHT_BIT_STEP).toShort()
      }
    }
  }
  return Tile(width, height, samples)
}

private suspend fun alphaTile(
  frame: DecodedFrame,
  item: Size,
  alpha: HeifAlpha,
): Tile? {
  val planes = frame.planes()
  val width = minOf(frame.visibleRect.width, item.width)
  val height = minOf(frame.visibleRect.height, item.height)
  val depth = planes?.depth ?: EIGHT_BITS
  val rgba = if (planes == null) convertedRgba(frame) ?: return null else null
  val samples = ShortArray(width * height * TEXELS)
  val fullRange = plainRange(frame, alpha.fullRange, alpha.fullRange)
  val peak = (1 shl depth) - 1
  val clear = LIMITED_CLEAR shl (depth - EIGHT_BITS)
  val opaque = LIMITED_OPAQUE shl (depth - EIGHT_BITS)
  for (row in 0 until height) {
    for (column in 0 until width) {
      val code =
        planes?.luma?.get(row * planes.width + column)
          ?: (rgba!![(row * frame.visibleRect.width + column) * TEXELS].toInt() and BYTE_MASK)
      val full =
        if (fullRange) code.toLong() * TOP_SAMPLE / peak else (code - clear).toLong() * TOP_SAMPLE / (opaque - clear)
      samples[(row * width + column) * TEXELS + ALPHA] = full.coerceIn(0, TOP_SAMPLE.toLong()).toShort()
    }
  }
  return Tile(width, height, samples)
}

private fun plainRange(
  frame: DecodedFrame,
  stream: Boolean,
  rule: Boolean,
): Boolean {
  val delivered = frame.colorSpace.fullRange?.toBoolean()
  return if (delivered == null || delivered == stream) rule else delivered
}

private const val EIGHT_BITS = 8
private const val TEXELS = 4
private const val RGB = 3
private const val ALPHA = 3
private const val BYTE_MASK = 0xFF
private const val LIMITED_CLEAR = 16
private const val LIMITED_OPAQUE = 235
