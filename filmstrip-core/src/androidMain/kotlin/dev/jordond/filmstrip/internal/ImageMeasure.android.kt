package dev.jordond.filmstrip.internal

import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.ALPHA_HEADER_BYTES
import dev.jordond.filmstrip.picture.imageHasAlphaOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

internal actual suspend fun measureImage(image: ImageSource): ImageMeasurement =
  withContext(Dispatchers.IO) {
    val bounds =
      when (val opened = image.open()) {
        is Opened.Refused -> {
          return@withContext ImageMeasurement.Unreadable(opened.reason)
        }
        Opened.ContextMissing -> {
          return@withContext ImageMeasurement.Refused(FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT))
        }
        is Opened.Stream -> {
          opened.stream.use { it.readBounds() } ?: return@withContext ImageMeasurement.Unreadable()
        }
      }
    val hasAlpha = (image.open() as? Opened.Stream)?.stream?.use { it.readHeader() }?.let(::imageHasAlphaOf) ?: false
    val orientation = (image.open() as? Opened.Stream)?.stream?.use { it.readOrientation() } ?: EXIF_ORIENTATION_NORMAL

    ImageMeasurement.Measured(
      size = bounds.size,
      exifOrientation = orientation,
      format = bounds.mimeType.substringAfterLast('/'),
      hasAlpha = hasAlpha,
    )
  }

private fun InputStream.readBounds(): ImageBounds? {
  val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeStream(this, null, options)
  if (options.outWidth <= 0 || options.outHeight <= 0) return null

  return ImageBounds(
    size = Size(options.outWidth, options.outHeight),
    mimeType = options.outMimeType.orEmpty(),
  )
}

private fun InputStream.readHeader(): ByteArray {
  val buffer = ByteArray(ALPHA_HEADER_BYTES)
  var filled = 0
  while (filled < buffer.size) {
    val read = read(buffer, filled, buffer.size - filled)
    if (read <= 0) break
    filled += read
  }

  return buffer.copyOf(filled)
}

private fun InputStream.readOrientation(): Int =
  try {
    ExifInterface(this).getAttributeInt(ExifInterface.TAG_ORIENTATION, EXIF_ORIENTATION_NORMAL)
  } catch (unreadable: IOException) {
    EXIF_ORIENTATION_NORMAL
  }

private fun ImageSource.open(): Opened {
  val stream =
    try {
      when (val arm = this) {
        is ImageSource.Path -> {
          File(arm.path).takeIf { it.isFile }?.let(::FileInputStream)
        }
        is ImageSource.Uri -> {
          val context = FilmstripContext.get() ?: return Opened.ContextMissing
          context.contentResolver.openInputStream(Uri.parse(arm.uri))
        }
        is ImageSource.Bytes -> {
          ByteArrayInputStream(arm.unsafeBytes())
        }
      }
    } catch (unreadable: IOException) {
      return Opened.Refused(unreadable.message ?: UNREADABLE)
    } catch (denied: SecurityException) {
      return Opened.Refused(denied.message ?: READ_DENIED)
    }

  return if (stream == null) Opened.Refused(UNREADABLE) else Opened.Stream(stream)
}

private sealed interface Opened {
  class Stream(
    val stream: InputStream,
  ) : Opened

  class Refused(
    val reason: String,
  ) : Opened

  data object ContextMissing : Opened
}

private const val READ_DENIED = "Reading the image was denied."

private class ImageBounds(
  val size: Size,
  val mimeType: String,
)
