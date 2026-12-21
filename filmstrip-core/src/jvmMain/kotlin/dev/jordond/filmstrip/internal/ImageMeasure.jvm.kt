package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.filePathOf
import dev.jordond.filmstrip.picture.exifOrientationOf
import dev.jordond.filmstrip.picture.imageMediaTypeOf
import dev.jordond.filmstrip.picture.pictureHasAlphaOf
import dev.jordond.filmstrip.picture.pictureStoredSizeOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.stream.ImageInputStream

internal actual suspend fun measureImage(image: ImageSource): ImageMeasurement =
  withContext(Dispatchers.IO) {
    val stream = image.openImageStream() ?: return@withContext ImageMeasurement.Unreadable()

    try {
      val orientation =
        when (val arm = image) {
          is ImageSource.Bytes -> {
            exifOrientationOf(arm.unsafeBytes())
          }
          is ImageSource.Path, is ImageSource.Uri -> {
            exifOrientationOf(stream.length()) { start, count -> stream.readAt(start, count) }
          }
        }
      val hasAlpha =
        when (val arm = image) {
          is ImageSource.Bytes -> {
            pictureHasAlphaOf(arm.unsafeBytes())
          }
          is ImageSource.Path, is ImageSource.Uri -> {
            pictureHasAlphaOf(stream.length()) { start, count -> stream.readAt(start, count) }
          }
        }
      stream.seek(0)

      val stored =
        when (val arm = image) {
          is ImageSource.Bytes -> {
            pictureStoredSizeOf(arm.unsafeBytes())
          }
          is ImageSource.Path, is ImageSource.Uri -> {
            pictureStoredSizeOf(stream.length()) { start, count -> stream.readAt(start, count) }
          }
        }
      stream.seek(0)

      val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull()
      try {
        if (reader != null) reader.input = stream
        val size = stored ?: reader?.let { Size(it.getWidth(FIRST_IMAGE), it.getHeight(FIRST_IMAGE)) }
        if (size == null) {
          ImageMeasurement.Unreadable()
        } else {
          ImageMeasurement.Measured(
            size = size,
            exifOrientation = orientation,
            format = reader?.formatName?.lowercase() ?: formatOf(image, stream),
            hasAlpha = hasAlpha,
          )
        }
      } finally {
        reader?.dispose()
      }
    } catch (unreadable: IOException) {
      ImageMeasurement.Unreadable()
    } finally {
      stream.close()
    }
  }

private fun formatOf(
  image: ImageSource,
  stream: ImageInputStream,
): String {
  val header =
    when (val arm = image) {
      is ImageSource.Bytes -> arm.unsafeBytes().copyOf(minOf(arm.unsafeBytes().size, HEADER_BYTES))
      is ImageSource.Path, is ImageSource.Uri -> stream.readAt(0, HEADER_BYTES)
    }

  return imageMediaTypeOf(header).substringAfterLast('/')
}

private fun ImageInputStream.readAt(
  start: Long,
  count: Int,
): ByteArray {
  seek(start)
  val buffer = ByteArray(count)
  var filled = 0
  while (filled < buffer.size) {
    val read = read(buffer, filled, buffer.size - filled)
    if (read <= 0) break
    filled += read
  }

  return buffer.copyOf(filled)
}

private fun ImageSource.openImageStream(): ImageInputStream? =
  try {
    when (val arm = this) {
      is ImageSource.Path -> {
        File(arm.path).takeIf { it.isFile }?.let(ImageIO::createImageInputStream)
      }
      is ImageSource.Uri -> {
        val named = filePathOf(arm.uri)?.let(::File)
        named?.takeIf { it.isFile }?.let(ImageIO::createImageInputStream)
      }
      is ImageSource.Bytes -> {
        ImageIO.createImageInputStream(ByteArrayInputStream(arm.unsafeBytes()))
      }
    }
  } catch (unreadable: IOException) {
    null
  }

private const val FIRST_IMAGE = 0
private const val HEADER_BYTES = 64
