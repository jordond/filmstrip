package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import dev.jordond.filmstrip.geometry.Size
import java.io.ByteArrayOutputStream

internal fun flatPngOf(
  size: Size,
  argb: Int,
): ByteArray {
  val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
  try {
    bitmap.eraseColor(argb)
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }.toByteArray()
  } finally {
    bitmap.recycle()
  }
}
