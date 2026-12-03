@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.Blob
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.codedSizeOf
import dev.jordond.filmstrip.media.createImageBitmap
import dev.jordond.filmstrip.media.fetch
import dev.jordond.filmstrip.media.imageRotationOf
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.ALPHA_HEADER_BYTES
import dev.jordond.filmstrip.picture.ByteRangeRead
import dev.jordond.filmstrip.picture.exifOrientationOf
import dev.jordond.filmstrip.picture.imageHasAlphaOf
import dev.jordond.filmstrip.picture.imageMediaTypeOf
import dev.jordond.filmstrip.picture.pictureExtentOf
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal actual suspend fun measureImage(image: ImageSource): ImageMeasurement {
  val blob = image.asBlob() ?: return ImageMeasurement.Unreadable()

  val bitmap =
    awaitCatching { createImageBitmap(blob, orientedBitmapOptions()).await() }.getOrNull()
      ?: return ImageMeasurement.Unreadable()

  val shown =
    try {
      Size(bitmap.width, bitmap.height)
    } finally {
      bitmap.close()
    }

  val orientation: Int
  val header: ByteArray
  val stored: Size?
  if (image is ImageSource.Bytes) {
    orientation = exifOrientationOf(image.unsafeBytes())
    stored = pictureExtentOf(image.unsafeBytes())
    header = image.unsafeBytes().copyOf(minOf(image.unsafeBytes().size, ALPHA_HEADER_BYTES))
  } else {
    val read: ByteRangeRead = { start, count -> blob.readRange(start, count) }
    orientation = exifOrientationOf(blob.size.toLong(), read)
    stored = pictureExtentOf(blob.size.toLong(), read)
    header = blob.readRange(0, ALPHA_HEADER_BYTES)
  }

  return ImageMeasurement.Measured(
    size = stored ?: codedSizeOf(shown, imageRotationOf(orientation)),
    exifOrientation = orientation,
    format = blob.type.substringAfterLast('/'),
    hasAlpha = imageHasAlphaOf(header),
  )
}

private suspend fun Blob.readRange(
  start: Long,
  count: Int,
): ByteArray =
  awaitCatching {
    slice(start.toDouble(), (start + count).toDouble()).arrayBuffer().await().toByteArray()
  }.getOrDefault(ByteArray(0))

private suspend fun ImageSource.asBlob(): Blob? =
  when (val arm = this) {
    is ImageSource.Bytes -> {
      blobOf(arm.unsafeBytes(), imageMediaTypeOf(arm.unsafeBytes()))
    }
    is ImageSource.Path -> {
      null
    }
    is ImageSource.Uri -> {
      awaitCatching {
        fetch(arm.uri)
          .await()
          .takeIf { it.ok }
          ?.blob()
          ?.await()
      }.getOrNull()
    }
  }

internal expect fun orientedBitmapOptions(): JsAny
