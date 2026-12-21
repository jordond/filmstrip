package dev.jordond.filmstrip.compose.overlay

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.ByteArrayOutputStream

internal actual fun ImageBitmap.encodePng(): ByteArray {
  val out = ByteArrayOutputStream()
  check(asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) { "The bitmap did not encode." }
  return out.toByteArray()
}

private const val PNG_QUALITY = 100
