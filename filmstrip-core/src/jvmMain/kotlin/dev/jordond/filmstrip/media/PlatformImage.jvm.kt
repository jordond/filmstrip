package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.still.StillEncoder
import java.awt.image.BufferedImage

/**
 * The JVM form, wrapping a [BufferedImage].
 *
 * The image belongs to this object. Nothing else may hold it after [close]. There is no native
 * buffer to free here, so [close] only drops the references to the image and to the encoder a frame carries to write
 * WebP.
 */
public actual class PlatformImage
  @InternalFilmstripApi
  constructor(
    private var image: BufferedImage?,
    private var stillEncoder: StillEncoder?,
  ) : AutoCloseable {
    @InternalFilmstripApi
    public constructor(image: BufferedImage?) : this(image, null)

    public actual val widthPx: Int
      get() = image?.width ?: 0

    public actual val heightPx: Int
      get() = image?.height ?: 0

    public fun asBufferedImage(): BufferedImage? = image

    internal fun encoderForStills(): StillEncoder? = stillEncoder

    public actual fun toRgba8888(): ByteArray {
      val source = image ?: return ByteArray(0)
      val width = source.width
      val height = source.height
      val argb = source.getRGB(0, 0, width, height, null, 0, width)
      val bytes = ByteArray(width * height * BYTES_PER_PIXEL)

      argb.forEachIndexed { index, pixel ->
        val offset = index * BYTES_PER_PIXEL
        bytes[offset] = (pixel shr RED_SHIFT).toByte()
        bytes[offset + 1] = (pixel shr GREEN_SHIFT).toByte()
        bytes[offset + 2] = pixel.toByte()
        bytes[offset + 3] = (pixel shr ALPHA_SHIFT).toByte()
      }

      return bytes
    }

    actual override fun close() {
      image = null
      stillEncoder = null
    }
  }

private const val BYTES_PER_PIXEL = 4
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
