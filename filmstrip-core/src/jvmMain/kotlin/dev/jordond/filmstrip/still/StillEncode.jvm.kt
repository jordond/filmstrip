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
        val encoder = encoderForStills()
        if (encoder == null) {
          StillBytes.Failure(unsupportedStillFormat(spec.format, NO_WEBP_ENCODER))
        } else {
          webpBytes(encoder, source.prepared(spec.format, size), spec, size)
        }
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

private suspend fun webpBytes(
  encoder: StillEncoder,
  image: BufferedImage,
  spec: StillSpec,
  size: Size,
): StillBytes {
  val argb = image.getRGB(0, 0, size.width, size.height, null, 0, size.width)
  val rgba = ByteArray(argb.size * BYTES_PER_PIXEL)
  argb.forEachIndexed { index, pixel ->
    val offset = index * BYTES_PER_PIXEL
    rgba[offset] = (pixel shr RED_SHIFT).toByte()
    rgba[offset + 1] = (pixel shr GREEN_SHIFT).toByte()
    rgba[offset + 2] = pixel.toByte()
    rgba[offset + 3] = (pixel shr ALPHA_SHIFT).toByte()
  }

  return when (val written = encoder.webp(rgba, size, spec.qualityPercent)) {
    is WebpBytes.Written -> StillBytes.Success(written.bytes, size, spec.format)
    is WebpBytes.Unavailable -> StillBytes.Failure(unsupportedStillFormat(spec.format, written.reason))
    is WebpBytes.Failed -> StillBytes.Failure(written.error)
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

private const val NO_WEBP_ENCODER = "The JDK's ImageIO, with no ffmpeg that has libwebp behind this frame,"

private const val BYTES_PER_PIXEL = 4

private const val ALPHA_SHIFT = 24

private const val RED_SHIFT = 16

private const val GREEN_SHIFT = 8

private const val NO_PNG_WRITER = "ImageIO found no PNG writer on this JDK."

private const val NO_JPEG_WRITER = "ImageIO found no JPEG writer on this JDK."
