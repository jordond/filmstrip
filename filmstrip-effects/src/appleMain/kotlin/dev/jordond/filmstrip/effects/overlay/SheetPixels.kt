package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.animated.CompositeResult
import dev.jordond.filmstrip.picture.animated.compositeFrames
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreImage.CIImage
import platform.Foundation.NSLock

@OptIn(ExperimentalForeignApi::class)
internal class SheetPixels(
  val cell: Size,
  private val cells: Map<PictureCrop, OverlayPixels>,
  val capacity: Int,
) {
  private val lock = NSLock()
  private val recent = ArrayDeque<OverlayPixels>()

  var conversions: Int = 0
    private set

  val kept: Int get() = recent.size

  fun enteringFrame(
    crop: PictureCrop,
    transfer: HdrTransfer?,
    colorSpace: ColorSpace,
  ): CIImage {
    val pixels = cells.getValue(crop)
    lock.lock()
    try {
      if (!recent.remove(pixels)) {
        conversions++
        if (recent.size == capacity) recent.removeFirst().dropFloats()
      }
      recent.addLast(pixels)
      return pixels.enteringFrame(transfer, colorSpace)
    } finally {
      lock.unlock()
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
@Suppress("LongParameterList")
internal fun OverlayPixels.cutInto(
  crops: List<PictureCrop>,
  drawnAtColor: Boolean,
  bandTexels: Int = BAND_TEXELS,
  ceiling: Long = PICTURE_PEAK_CEILING,
): PictureRead<SheetPixels> {
  val cell = crops.first().size
  val peak = sheetPeakBytes(held.bytes, cell, crops.size, drawnAtColor, bandTexels, ceiling)
  if (peak == null || peak > ceiling) return PictureRead.Unsupported(sheetTooLargeToDraw(size, cell, ceiling))
  val described = color
  val cut = HashMap<PictureCrop, OverlayPixels>(crops.size)
  for (shown in crops) {
    val stored = shown.storedUnder(orientation, size, crop)
    val codes = held.cutTo(stored) ?: return PictureRead.Unsupported(SHEET_NOT_A_BITMAP)
    cut[shown] =
      OverlayPixels(codes, { described }, reader, bandTexels = bandTexels, ceiling = ceiling, orientation = orientation)
  }
  return PictureRead.Read(SheetPixels(cell, cut, floatCapacity(held.bytes, cell, crops.size, bandTexels, ceiling)))
}

internal fun AnimatedFlipbookRead.Drawn.framesAsPixels(): PictureRead<SheetPixels> {
  val described = color
  val cells = HashMap<PictureCrop, OverlayPixels>(picture.frames.size)
  var unreadable: PictureRead<Nothing>? = null
  val result =
    compositeFrames(picture, ::stillSamplesOf) { index, canvas ->
      if (unreadable != null) return@compositeFrames
      when (val codes = canvas.frameCodes()) {
        is PictureRead.Read -> cells[grid.cells[index]] = OverlayPixels(codes.value, { described })
        is PictureRead.Refused -> unreadable = codes
        is PictureRead.Unsupported -> unreadable = codes
        PictureRead.Unreadable -> unreadable = PictureRead.Unreadable
      }
    }
  unreadable?.let { return it }
  if (result is CompositeResult.Refused) return PictureRead.Unsupported(result.message)
  return PictureRead.Read(SheetPixels(picture.shown, cells, MIN_FLOATS_KEPT))
}

private fun PictureCrop.storedUnder(
  orientation: PictureOrientation,
  shown: Size,
  clap: PictureCrop?,
): PictureCrop {
  val first = orientation.sourceOf(left, top, shown)
  val last = orientation.sourceOf(left + size.width - 1, top + size.height - 1, shown)
  val width = if (orientation.swapsAxes) size.height else size.width
  val height = if (orientation.swapsAxes) size.width else size.height
  return PictureCrop(
    minOf(first.x, last.x) + (clap?.left ?: 0),
    minOf(first.y, last.y) + (clap?.top ?: 0),
    Size(width, height),
  )
}

internal fun sheetPeakBytes(
  held: Long?,
  cell: Size,
  cells: Int,
  drawnAtColor: Boolean,
  bandTexels: Int = BAND_TEXELS,
  ceiling: Long = PICTURE_PEAK_CEILING,
): Long? {
  if (!drawnAtColor) return picturePeakBytes(held, band = 0L, made = 0L)
  val band = drawnBandBytes(cell.width.toLong(), cell.height.toLong(), bandTexels)
  val floats =
    cell.width.toLong() * cell.height * FLOAT_TEXEL_BYTES * floatCapacity(held, cell, cells, bandTexels, ceiling)
  return picturePeakBytes(held, band, floats)
}

internal fun floatCapacity(
  held: Long?,
  cell: Size,
  cells: Int,
  bandTexels: Int = BAND_TEXELS,
  ceiling: Long = PICTURE_PEAK_CEILING,
): Int {
  val band =
    drawnBandBytes(cell.width.toLong(), cell.height.toLong(), bandTexels) ?: return minOf(cells, MIN_FLOATS_KEPT)
  val room = ceiling - (held ?: 0L) - band
  val fit = room / (cell.width.toLong() * cell.height * FLOAT_TEXEL_BYTES)
  return minOf(cells.toLong(), maxOf(MIN_FLOATS_KEPT.toLong(), fit)).toInt()
}

internal fun sheetTooLargeToDraw(
  sheet: Size,
  cell: Size,
  ceiling: Long,
): String =
  "The ${sheet.width} by ${sheet.height} sprite sheet is too large to draw at its color. Its decoded bytes, the " +
    "band read back from a ${cell.width} by ${cell.height} cell and the floats of at least $MIN_FLOATS_KEPT cells " +
    "must fit in $ceiling bytes."

internal const val SHEET_NOT_A_BITMAP = "The sprite sheet's decoded picture holds no bitmap to cut its cells from."

internal const val MIN_FLOATS_KEPT: Int = 2
