package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage

internal val OverlayPixels.stored: ShortArray?
  get() = codeReader?.let { codes.storedSamples(size, it) }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.storedSamples(
  size: Size,
  reader: CIContext,
  bandTexels: Int = BAND_TEXELS,
): ShortArray {
  val samples = ShortArray(size.width * size.height * CHANNELS)
  StoredBands(this, size, reader, bandTexels).forEach { row, band ->
    band.copyInto(samples, row * size.width * CHANNELS)
  }
  return samples
}

private const val CHANNELS = 4
