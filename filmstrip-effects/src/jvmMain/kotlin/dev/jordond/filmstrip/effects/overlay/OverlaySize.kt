package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.describe
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO

internal inline fun ImageSource.shownSize(refuse: (String) -> Nothing): Size {
  val bytes = encodedBytes() ?: refuse(unreadableImageFile(this))
  return shownOf(bytes, measureOverlay(bytes) ?: refuse(UNREADABLE_IMAGE))
}

internal fun shownOf(
  bytes: ByteArray,
  stored: Size,
): Size = orientationLeftOf(bytes).orientedSize(cropLeftOf(bytes)?.size ?: stored)

internal fun measureOverlay(bytes: ByteArray): Size? {
  val stream = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)) ?: return null

  return try {
    val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull()
    reader?.let {
      try {
        it.input = stream
        Size(it.getWidth(FIRST_IMAGE), it.getHeight(FIRST_IMAGE))
      } finally {
        it.dispose()
      }
    }
  } catch (unreadable: IOException) {
    null
  } finally {
    stream.close()
  }
}

private const val FIRST_IMAGE = 0

internal const val UNREADABLE_IMAGE =
  "The overlay image could not be read. An overlay is sized and placed against the picture's own " +
    "pixels, so this backend reads its header, and neither the JDK nor this ffmpeg could read it. " +
    "Check that the path or URL is readable by this process, and that the bytes are a picture this " +
    "ffmpeg build decodes."

internal fun unreadableImageFile(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be read. An overlay is sized and placed against the picture's " +
    "own pixels, so this backend reads its header, and this process found no file there to read. Check that the " +
    "path or URL names a file readable by this process."
