package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.media.filePathOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

internal actual suspend fun PlatformImage.encode(
  spec: StillSpec,
  size: Size,
): StillBytes =
  withContext(Dispatchers.IO) {
    val source = asBufferedImage() ?: return@withContext StillBytes.Failure(closedFrame())

    when (spec.format) {
      StillFormat.Png -> {
        pngBytes(source.prepared(spec.format, size))?.let { StillBytes.Success(it, size, spec.format) }
          ?: StillBytes.Failure(FilmstripError.Underlying(null, NO_PNG_WRITER))
      }
      StillFormat.Jpeg -> {
        jpegBytes(source.prepared(spec.format, size), spec.qualityFraction.toFloat())
          ?.let { StillBytes.Success(it, size, spec.format) }
          ?: StillBytes.Failure(FilmstripError.Underlying(null, NO_JPEG_WRITER))
      }
      StillFormat.Webp -> {
        StillBytes.Failure(unsupportedStillFormat(spec.format, TARGET))
      }
    }
  }

internal actual suspend fun writeStill(
  bytes: ByteArray,
  to: MediaSink,
  format: StillFormat,
): StillWrite =
  withContext(Dispatchers.IO) {
    writeStillToFiles(bytes, to, { temporaryStillPath(format) }) { uri ->
      writeStillFileUrl(bytes, uri, filePathOf(uri))
    }
  }

private fun BufferedImage.prepared(
  format: StillFormat,
  size: Size,
): BufferedImage {
  val wanted = if (format == StillFormat.Jpeg) BufferedImage.TYPE_INT_RGB else BufferedImage.TYPE_INT_ARGB
  if (width == size.width && height == size.height && type == wanted) return this

  val target = BufferedImage(size.width, size.height, wanted)
  val graphics = target.createGraphics()
  try {
    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    graphics.drawImage(this, 0, 0, size.width, size.height, null)
  } finally {
    graphics.dispose()
  }
  return target
}

private fun pngBytes(image: BufferedImage): ByteArray? {
  val stream = ByteArrayOutputStream()
  return if (ImageIO.write(image, "png", stream)) stream.toByteArray() else null
}

private fun jpegBytes(
  image: BufferedImage,
  quality: Float,
): ByteArray? {
  val writer = ImageIO.getImageWritersByFormatName("jpeg").let { if (it.hasNext()) it.next() else null } ?: return null
  val bytes = ByteArrayOutputStream()

  return try {
    ImageIO.createImageOutputStream(bytes).use { output ->
      writer.output = output
      val params =
        writer.defaultWriteParam.apply {
          compressionMode = ImageWriteParam.MODE_EXPLICIT
          compressionQuality = quality
        }
      writer.write(null, IIOImage(image, null, null), params)
    }
    bytes.toByteArray()
  } finally {
    writer.dispose()
  }
}

private const val TARGET = "The JDK's ImageIO"

private const val NO_PNG_WRITER = "ImageIO found no PNG writer on this JDK."

private const val NO_JPEG_WRITER = "ImageIO found no JPEG writer on this JDK."
