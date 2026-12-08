package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.Format
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MovieBoxSpots
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.isPlausiblePixelAspect
import dev.jordond.filmstrip.media.movieBoxSpotsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.floor

internal object Media3Mp4Patch {
  suspend fun patch(
    path: String,
    container: Container,
    pixelAspect: Format? = null,
  ): String? =
    withContext(Dispatchers.IO) {
      if (container != Container.Mov && pixelAspect == null) return@withContext null
      ensureActive()
      try {
        RandomAccessFile(path, "rw").use { file ->
          val spots =
            movieBoxSpotsOf(file.length()) { start, count -> file.readAt(start, count) }
              ?: return@use "$MUXER wrote a file with no ftyp and moov box to patch."
          val paspSpot = spots.pixelAspect
          val sizeSpot = spots.trackSize
          if (pixelAspect != null && (paspSpot == null || sizeSpot == null)) {
            return@use "$MUXER wrote a video track with no pasp or tkhd box to patch."
          }
          if (container == Container.Mov) file.writeQuickTimeBrand(spots)
          if (pixelAspect != null) file.writePixelAspect(checkNotNull(paspSpot), checkNotNull(sizeSpot), pixelAspect)
          null
        }
      } catch (failed: IOException) {
        "$MUXER wrote a file that could not be patched: ${failed.failureDetail()}"
      }
    }

  internal const val MUXER: String = "media3's Mp4Muxer"

  private fun RandomAccessFile.writeQuickTimeBrand(spots: MovieBoxSpots) {
    seek(spots.majorBrand)
    write(QUICKTIME_BRAND)
    seek(spots.minorVersion)
    write(QUICKTIME_MINOR_VERSION)
    repeat(spots.compatibleBrandCount) { index ->
      seek(spots.compatibleBrands + index * BRAND_BYTES)
      write(QUICKTIME_BRAND)
    }
  }

  private fun RandomAccessFile.writePixelAspect(
    paspSpot: Long,
    sizeSpot: Long,
    format: Format,
  ) {
    val ratio = format.pixelWidthHeightRatio
    val (horizontal, vertical) = if (isPlausiblePixelAspect(ratio)) pixelAspectFractionOf(ratio) else 1L to 1L
    val shown = displaySizeOf(Size(format.width, format.height), 0, ratio)
    seek(paspSpot)
    writeInt(horizontal.toInt())
    writeInt(vertical.toInt())
    seek(sizeSpot)
    writeInt(shown.width shl FIXED_POINT_SHIFT)
    writeInt(shown.height shl FIXED_POINT_SHIFT)
  }

  private fun RandomAccessFile.readAt(
    start: Long,
    count: Int,
  ): ByteArray {
    val buffer = ByteArray(count)
    seek(start)
    var read = 0
    while (read < count) {
      val step = read(buffer, read, count - read)
      if (step < 0) break
      read += step
    }
    return buffer.copyOf(read)
  }

  private val QUICKTIME_BRAND = byteArrayOf(0x71, 0x74, 0x20, 0x20)
  private val QUICKTIME_MINOR_VERSION = byteArrayOf(0, 0, 0x02, 0)
  private const val BRAND_BYTES = 4L
  private const val FIXED_POINT_SHIFT = 16
}

/**
 * The smallest whole pair whose width over height, read as a [Float], is [ratio], found as the first continued
 * fraction convergent that reads back equal.
 *
 * Both numbers fit the four unsigned bytes a `pasp` box gives each.
 */
internal fun pixelAspectFractionOf(ratio: Float): Pair<Long, Long> {
  var remainder = ratio.toDouble()
  var previous = 0L to 1L
  var current = 1L to 0L
  repeat(MAX_CONVERGENTS) {
    val whole = floor(remainder).toLong()
    val next = (whole * current.first + previous.first) to (whole * current.second + previous.second)
    if (next.first > UNSIGNED_MAX || next.second > UNSIGNED_MAX) return current.takeIf { it.second > 0 } ?: (1L to 1L)
    previous = current
    current = next
    if (current.first.toFloat() / current.second == ratio) return current
    val fraction = remainder - whole
    if (fraction == 0.0) return current
    remainder = 1.0 / fraction
  }
  return current
}

private const val MAX_CONVERGENTS = 40
private const val UNSIGNED_MAX = 0xFFFF_FFFFL
