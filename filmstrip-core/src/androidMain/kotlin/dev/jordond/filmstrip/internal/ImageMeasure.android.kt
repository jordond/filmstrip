package dev.jordond.filmstrip.internal

import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.MAX_WALK_BYTES
import dev.jordond.filmstrip.picture.pictureHasAlphaOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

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
    val hasAlpha = bounds.mimeType !in ANDROID_ALPHA_DROPPING_MIME_TYPES && image.hasAlpha()
    val orientation = (image.open() as? Opened.Stream)?.stream?.use { it.readOrientation() } ?: EXIF_ORIENTATION_NORMAL

    ImageMeasurement.Measured(
      size = bounds.size,
      exifOrientation = orientation,
      format = bounds.mimeType.substringAfterLast('/'),
      hasAlpha = hasAlpha,
    )
  }

internal val ANDROID_ALPHA_DROPPING_MIME_TYPES: Set<String> = setOf("image/heic", "image/heif")

private fun InputStream.readBounds(): ImageBounds? {
  val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeStream(this, null, options)
  if (options.outWidth <= 0 || options.outHeight <= 0) return null

  return ImageBounds(
    size = Size(options.outWidth, options.outHeight),
    mimeType = options.outMimeType.orEmpty(),
  )
}

private suspend fun ImageSource.hasAlpha(): Boolean =
  when (val arm = this) {
    is ImageSource.Bytes -> {
      pictureHasAlphaOf(arm.unsafeBytes())
    }
    is ImageSource.Path -> {
      val file = File(arm.path).takeIf { it.isFile }
      if (file == null) false else FileInputStream(file).use { it.hasAlphaFrom(file.length()) }
    }
    is ImageSource.Uri -> {
      val descriptor = FilmstripContext.get()?.contentResolver?.openFileDescriptor(Uri.parse(arm.uri), "r")
      if (descriptor == null) {
        false
      } else {
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.hasAlphaFrom(descriptor.statSize) }
      }
    }
  }

private suspend fun FileInputStream.hasAlphaFrom(size: Long): Boolean {
  val ranged =
    if (size < 0) {
      null
    } else {
      try {
        pictureHasAlphaOf(size) { start, count -> channel.readAt(start, count) }
      } catch (unseekable: IOException) {
        null
      }
    }

  return ranged ?: pictureHasAlphaOf(readUpTo(MAX_WALK_BYTES))
}

private fun InputStream.readUpTo(limit: Long): ByteArray {
  val out = ByteArrayOutputStream()
  val buffer = ByteArray(READ_CHUNK)
  var total = 0L
  while (total < limit) {
    val read = read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
    if (read <= 0) break
    out.write(buffer, 0, read)
    total += read
  }

  return out.toByteArray()
}

private fun FileChannel.readAt(
  start: Long,
  count: Int,
): ByteArray {
  val buffer = ByteBuffer.allocate(count)
  while (buffer.hasRemaining()) {
    if (read(buffer, start + buffer.position()) < 0) break
  }

  return buffer.array().copyOf(buffer.position())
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

private const val READ_CHUNK = 8192
private const val READ_DENIED = "Reading the image was denied."

private class ImageBounds(
  val size: Size,
  val mimeType: String,
)
