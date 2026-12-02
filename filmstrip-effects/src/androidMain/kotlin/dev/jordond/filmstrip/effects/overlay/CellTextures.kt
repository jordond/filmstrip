package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.animated.CompositeResult
import dev.jordond.filmstrip.picture.animated.compositeFrames
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import androidx.media3.common.util.Size as Media3Size

internal class CellBitmaps(
  val bitmaps: Map<PictureCrop, Bitmap>,
  val cell: Size,
  private val flipbook: Flipbook,
  private val drawnStart: Duration,
  private val rate: FrameRate,
  private val luminance: Map<PictureCrop, Float> = emptyMap(),
) {
  fun timedAs(
    drawnStart: Duration,
    rate: FrameRate,
  ): CellBitmaps = CellBitmaps(bitmaps, cell, flipbook, drawnStart, rate, luminance)

  fun luminanceAt(presentationTimeUs: Long): Float? = luminance[shownAt(presentationTimeUs)]

  fun shownAt(presentationTimeUs: Long): PictureCrop =
    flipbook.cellAt(drawnStart, presentationTimeUs.microseconds, rate)
}

internal class CellTextures(
  private val cells: CellBitmaps,
) {
  private val textures = HashMap<PictureCrop, Int>()
  private var shownAt: Long = UNSHOWN
  private var shown: PictureCrop? = null

  val size: Media3Size = Media3Size(cells.cell.width, cells.cell.height)

  fun luminanceAt(presentationTimeUs: Long): Float? = cells.luminanceAt(presentationTimeUs)

  fun textureAt(presentationTimeUs: Long): Int {
    val crop = cellAt(presentationTimeUs)
    textures[crop]?.let { return it }
    val made =
      try {
        GlUtil.createTexture(cells.bitmaps.getValue(crop))
      } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
      }
    textures[crop] = made
    return made
  }

  fun release() {
    var failure: GlUtil.GlException? = null
    for (texture in textures.values) {
      try {
        GlUtil.deleteTexture(texture)
      } catch (e: GlUtil.GlException) {
        failure = failure ?: e
      }
    }
    textures.clear()
    shown = null
    shownAt = UNSHOWN
    failure?.let { throw VideoFrameProcessingException(it) }
  }

  private fun cellAt(presentationTimeUs: Long): PictureCrop {
    val held = shown
    if (held != null && presentationTimeUs == shownAt) return held
    return cells.shownAt(presentationTimeUs).also {
      shown = it
      shownAt = presentationTimeUs
    }
  }

  private companion object {
    const val UNSHOWN = Long.MIN_VALUE
  }
}

internal fun Raster.cutCells(crops: List<PictureCrop>): Map<PictureCrop, Bitmap> {
  val cut = LinkedHashMap<PictureCrop, Bitmap>(crops.size)
  var done = false
  try {
    for (crop in crops) {
      val width = crop.size.width
      val height = crop.size.height
      val argb = IntArray(width * height)
      bitmap.getPixels(argb, 0, width, crop.left, crop.top, width, height)
      cut[crop] = straightBitmap(crop.size, argb)
    }
    done = true
  } finally {
    bitmap.recycle()
    if (!done) cut.values.forEach { it.recycle() }
  }
  return cut
}

internal fun cellsPeakBytes(
  sheet: Size,
  cell: Size,
  cells: Int,
): Long? {
  val cellBytes = bytesOf(cell.width.toLong(), cell.height.toLong(), cells.toLong())
  return picturePeakBytes(cellBytes, bytesOf(sheet.width.toLong(), sheet.height.toLong(), 1L), cellBytes)
}

internal fun sheetCellsRefusal(
  sheet: Size,
  cell: Size,
  cells: Int,
  maxSide: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
): String? {
  if (!fitsTextureSide(cell.width, cell.height, maxSide)) return cellPastTextureSide(cell, maxSide)
  val peak = cellsPeakBytes(sheet, cell, cells)
  return if (peak == null || peak > ceiling) sheetPastCeiling(sheet, cell, cells, ceiling) else null
}

internal fun cellPastTextureSide(
  cell: Size,
  maxSide: Int,
): String =
  "A ${cell.width} by ${cell.height} cell of the sprite sheet is too long to draw. An OpenGL ES texture on this " +
    "device holds at most $maxSide pixels on a side."

internal fun sheetPastCeiling(
  sheet: Size,
  cell: Size,
  cells: Int,
  ceiling: Long,
): String =
  "The ${sheet.width} by ${sheet.height} sprite sheet is too large to draw. Its $cells cells of ${cell.width} by " +
    "${cell.height}, the sheet they are cut from and a texture for each cell must fit in $ceiling bytes."

internal fun sheetAllocationFailed(
  sheet: Size,
  cells: Int,
): String =
  "The ${sheet.width} by ${sheet.height} sprite sheet could not be drawn, since this device could not allocate its " +
    "$cells cells."

private fun bytesOf(
  width: Long,
  height: Long,
  count: Long,
): Long? =
  try {
    Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(width, height), count), TEXEL_BYTES)
  } catch (_: ArithmeticException) {
    null
  }

private const val TEXEL_BYTES = 4L

internal sealed interface AnimatedCellsRead {
  class Made(
    val cells: CellBitmaps,
    val first: PictureCrop,
    val firstLuminance: Float,
  ) : AnimatedCellsRead

  class Refused(
    val message: String,
  ) : AnimatedCellsRead
}

internal fun AnimatedFlipbookRead.Drawn.cellsFor(
  transfer: HdrTransfer?,
  drawnStart: Duration,
  rate: FrameRate,
): AnimatedCellsRead {
  val canvas = picture.shown
  val bitmaps = LinkedHashMap<PictureCrop, Bitmap>(picture.frames.size)
  val luminance = HashMap<PictureCrop, Float>(picture.frames.size)
  val result =
    try {
      compositeFrames(picture, ::stillWebpSamples) { index, samples ->
        val raster = rasterOf(samples.rgba, canvas, transfer, color)
        bitmaps[grid.cells[index]] = raster.bitmap
        luminance[grid.cells[index]] = raster.hdrLuminance
      }
    } catch (_: OutOfMemoryError) {
      CompositeResult.Refused(animatedAllocationFailed(canvas, picture.frames.size))
    }
  if (result is CompositeResult.Refused) {
    bitmaps.values.forEach { it.recycle() }
    return AnimatedCellsRead.Refused(result.message)
  }
  val first = grid.cells.first()
  return AnimatedCellsRead.Made(
    CellBitmaps(bitmaps, canvas, flipbook, drawnStart, rate, luminance),
    first,
    luminance.getValue(first),
  )
}

internal fun animatedTextureRefusal(
  canvas: Size,
  maxSide: Int,
): String? =
  if (fitsTextureSide(canvas.width, canvas.height, maxSide)) {
    null
  } else {
    picturePastTextureSide(
      canvas.width,
      canvas.height,
      maxSide,
      OPEN_GL_ES,
    )
  }

internal fun animatedAllocationFailed(
  canvas: Size,
  frames: Int,
): String =
  "The $frames frames of this ${canvas.width} by ${canvas.height} animated picture could not be drawn, since this " +
    "device could not allocate a bitmap for each."
