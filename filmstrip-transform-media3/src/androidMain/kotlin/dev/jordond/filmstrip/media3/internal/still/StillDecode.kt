package dev.jordond.filmstrip.media3.internal.still

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.image.ImageDecoder
import androidx.media3.exoplayer.image.ImageDecoderException
import androidx.media3.exoplayer.image.ImageOutputBuffer
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effects.overlay.StillBitmap
import dev.jordond.filmstrip.effects.overlay.decodeStillBitmap
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import java.io.ByteArrayOutputStream

/**
 * Decodes the [bytes] of a still image into a bitmap that shows it upright, in sRGB codes.
 *
 * The decode applies the whole orientation the file carries, mirror included, and converts a tagged picture to sRGB.
 * A picture larger than this device draws is decoded at a lower resolution and the change is added to [limits], as is
 * anything this device's decoder could not keep of the picture. A GIF or an animated picture gives its first frame.
 *
 * @throws StillDecodeFailure when the bytes cannot be drawn.
 */
@InternalFilmstripApi
public fun decodeStill(
  bytes: ByteArray,
  limits: StillLimits = StillLimits(),
): Bitmap {
  val texture = deviceStillTexture()
  return when (val decoded = decodeStillBitmap(bytes, texture.target)) {
    is StillBitmap.Upright -> {
      decoded.limits.forEach(limits::report)
      decoded.scaledFrom?.let {
        limits.report(androidStillClamp(it, Size(decoded.bitmap.width, decoded.bitmap.height), texture))
      }
      decoded.bitmap
    }
    is StillBitmap.Refused -> {
      throw StillDecodeFailure(decoded.message)
    }
  }
}

/**
 * Raised when a still image cannot be decoded.
 */
@InternalFilmstripApi
public class StillDecodeFailure(
  message: String,
) : Exception(message)

/**
 * A [BitmapLoader] that reads every still through [decodeStill], so a GIF loads and no picture loses its mirror.
 */
@InternalFilmstripApi
public class StillBitmapLoader(
  context: Context,
  private val limits: StillLimits = StillLimits(),
) : BitmapLoader {
  private val sources = DefaultDataSource.Factory(context.applicationContext)
  private val executor: ListeningExecutorService = StillDecodeThread.executor

  override fun supportsMimeType(mimeType: String): Boolean = MimeTypes.isImage(mimeType)

  override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
    executor.submit<Bitmap> {
      decodeStill(data, limits)
    }

  override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
    executor.submit<Bitmap> { decodeStill(read(uri), limits) }

  private fun read(uri: Uri): ByteArray {
    val source = sources.createDataSource()
    try {
      val declared = source.open(DataSpec(uri))
      val chunk = ByteArray(READ_CHUNK)
      return readStillBytes(if (declared == C.LENGTH_UNSET.toLong()) null else declared, stillEncodedCeiling()) {
        val read = source.read(chunk, 0, chunk.size)
        if (read == C.RESULT_END_OF_INPUT) null else chunk.copyOf(read)
      }
    } finally {
      DataSourceUtil.closeQuietly(source)
    }
  }
}

/**
 * An [ImageDecoder.Factory] for the player that decodes every still through [decodeStill].
 */
@InternalFilmstripApi
public class StillImageDecoderFactory(
  private val limits: StillLimits = StillLimits(),
) : ImageDecoder.Factory {
  override fun supportsFormat(format: Format): Int =
    if (format.sampleMimeType?.let(MimeTypes::isImage) == true) {
      RendererCapabilities.create(C.FORMAT_HANDLED)
    } else {
      RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
    }

  override fun createImageDecoder(): ImageDecoder = StillImageDecoder(limits)
}

private class StillImageDecoder(
  private val limits: StillLimits,
) : SimpleDecoder<DecoderInputBuffer, ImageOutputBuffer, ImageDecoderException>(
    unfilled<DecoderInputBuffer>(),
    unfilled<ImageOutputBuffer>(),
  ),
  ImageDecoder {
  override fun getName(): String = "StillImageDecoder"

  override fun createInputBuffer(): DecoderInputBuffer =
    DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

  override fun createOutputBuffer(): ImageOutputBuffer =
    object : ImageOutputBuffer() {
      override fun release() = releaseOutputBuffer(this)
    }

  override fun createUnexpectedDecodeException(error: Throwable): ImageDecoderException =
    ImageDecoderException("Unexpected decode error", error)

  override fun decode(
    inputBuffer: DecoderInputBuffer,
    outputBuffer: ImageOutputBuffer,
    reset: Boolean,
  ): ImageDecoderException? {
    val data = checkNotNull(inputBuffer.data).duplicate()
    val bytes = ByteArray(data.remaining()).also { data.get(it) }
    try {
      outputBuffer.bitmap = decodeStill(bytes, limits)
    } catch (failure: StillDecodeFailure) {
      return ImageDecoderException(failure.message.orEmpty(), failure)
    }
    outputBuffer.timeUs = inputBuffer.timeUs
    return null
  }
}

@Suppress("UNCHECKED_CAST")
private inline fun <reified T : Any> unfilled(): Array<T> = arrayOfNulls<T>(1) as Array<T>

private const val READ_CHUNK = 64 * 1024

/**
 * The most encoded bytes of one still that are read, which is [ENCODED_HEAP_DIVISOR] times less than the Java heap this
 * process may grow to, and never more than [PICTURE_PEAK_CEILING].
 *
 * The bytes are held in a growing buffer and then copied once, and the decode that follows needs room beside them.
 */
@InternalFilmstripApi
public fun stillEncodedCeiling(maxHeap: Long = Runtime.getRuntime().maxMemory()): Long =
  minOf(PICTURE_PEAK_CEILING, maxHeap / ENCODED_HEAP_DIVISOR)

/**
 * How many times over the encoded bytes of a still are held while they are read.
 */
@InternalFilmstripApi
public val ENCODED_HEAP_DIVISOR: Int = 8

internal fun readStillBytes(
  declared: Long?,
  ceiling: Long,
  next: () -> ByteArray?,
): ByteArray {
  if (declared != null && declared > ceiling) throw StillDecodeFailure(stillTooLargeToRead(ceiling))
  try {
    val held = ByteArrayOutputStream(declared?.toInt() ?: READ_CHUNK)
    while (true) {
      val chunk = next() ?: return held.toByteArray()
      if (held.size() + chunk.size.toLong() > ceiling) throw StillDecodeFailure(stillTooLargeToRead(ceiling))
      held.write(chunk, 0, chunk.size)
    }
  } catch (_: OutOfMemoryError) {
    throw StillDecodeFailure(stillTooLargeToRead(ceiling))
  }
}

internal fun stillTooLargeToRead(ceiling: Long): String =
  "The still image is too large to read. Its encoded bytes must fit in $ceiling bytes, the most this device's memory " +
    "allows one still to hold."
