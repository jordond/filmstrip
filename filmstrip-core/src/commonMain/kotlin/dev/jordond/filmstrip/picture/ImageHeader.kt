package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.ascii

internal fun exifOrientationOf(picture: ByteArray): Int = pictureOrientationOf(picture).exif

internal suspend fun exifOrientationOf(
  size: Long,
  read: ByteRangeRead,
): Int = pictureOrientationOf(size, read).exif

internal fun imageMediaTypeOf(header: ByteArray): String {
  val view = ByteView(header, header.size)
  return when (view.container()) {
    PictureContainer.Jpeg -> {
      "image/jpeg"
    }
    PictureContainer.Png -> {
      "image/png"
    }
    PictureContainer.Webp -> {
      "image/webp"
    }
    PictureContainer.Gif -> {
      "image/gif"
    }
    PictureContainer.Tiff, PictureContainer.JxlCodestream, PictureContainer.JxlBoxed, PictureContainer.Heif -> {
      ""
    }
    null -> {
      if (view.matches(0, BMP_SIGNATURE)) "image/bmp" else ""
    }
  }
}

private val BMP_SIGNATURE = ascii("BM")
