package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed
import dev.jordond.filmstrip.picture.heif.heifHasAlpha
import dev.jordond.filmstrip.picture.png.PNG_IDAT
import dev.jordond.filmstrip.picture.png.PNG_IEND
import dev.jordond.filmstrip.picture.png.PNG_IHDR
import dev.jordond.filmstrip.picture.png.PNG_SIGNATURE
import dev.jordond.filmstrip.picture.png.PNG_TRNS

/**
 * Whether an encoded picture names an alpha channel, read straight out of its container without decoding it.
 *
 * - PNG: colour type 4 or 6, or a `tRNS` chunk ahead of the first `IDAT`.
 * - WebP: the alpha flag of the `VP8X` header, or the alpha bit of a lossless `VP8L` header.
 * - AVIF and HEIC: an `auxl` alpha item that refers to the primary item.
 * - GIF: a transparent index in the last graphic control extension ahead of the first image, or a first image that
 * does not cover the logical screen, since the rest of the screen stays transparent.
 * - JPEG XL: an extra channel of the alpha type in the image metadata, from a bare codestream or from the `jxlc` box
 * or the `jxlp` boxes of a boxed file.
 *
 * The container is walked through a [PictureWalk], the same walk the ranged read takes, so its reads stay inside
 * [bytes] and inside the walk's budget. Any other format, a truncated or malformed container and one that needs more
 * than the budget all give false.
 */
@InternalFilmstripApi
public fun pictureHasAlphaOf(bytes: ByteArray): Boolean = completeInPlace { pictureHasAlphaOf(ByteArrayPicture(bytes)) }

internal suspend fun pictureHasAlphaOf(
  size: Long,
  read: ByteRangeRead,
): Boolean = pictureHasAlphaOf(RangedPicture(size, read))

private suspend fun pictureHasAlphaOf(picture: PictureBytes): Boolean = walkPicture(picture) { hasAlpha() } == true

private suspend fun PictureWalk.hasAlpha(): Boolean =
  when (val container = container()) {
    PictureContainer.Png -> {
      pngHasAlpha()
    }
    PictureContainer.Webp -> {
      webpHasAlpha()
    }
    PictureContainer.Heif -> {
      heifMeta()?.let(::heifHasAlpha) == true
    }
    PictureContainer.Gif -> {
      gifHasAlpha()
    }
    PictureContainer.JxlCodestream, PictureContainer.JxlBoxed -> {
      jxlHeaderOf(jxlCodestreamHead(container, JXL_METADATA_BYTES)).hasAlpha
    }
    PictureContainer.Jpeg, PictureContainer.Tiff, null -> {
      false
    }
  }

private suspend fun PictureWalk.pngHasAlpha(): Boolean {
  var pos = PNG_SIGNATURE.size.toLong()
  while (true) {
    val length = u32(pos)
    if (length > size - pos - PNG_CHUNK_OVERHEAD) malformed()
    when (u32(pos + PNG_LENGTH_SIZE).toInt()) {
      PNG_IHDR -> if (u8(pos + PNG_CHUNK_HEADER + COLOUR_TYPE_AT) in ALPHA_COLOUR_TYPES) return true
      PNG_TRNS -> return true
      PNG_IDAT, PNG_IEND -> return false
    }
    pos += PNG_CHUNK_OVERHEAD + length
  }
}

private suspend fun PictureWalk.webpHasAlpha(): Boolean =
  when (u32(WEBP_FIRST_CHUNK).toInt()) {
    WEBP_VP8X -> u8(WEBP_DATA_AT) and VP8X_ALPHA_FLAG != 0
    WEBP_VP8L -> u8(WEBP_DATA_AT + VP8L_ALPHA_BYTE) and VP8L_ALPHA_BIT != 0
    else -> false
  }

private suspend fun PictureWalk.gifHasAlpha(): Boolean {
  val screenWidth = u16(GIF_SCREEN_WIDTH_AT, little = true)
  val screenHeight = u16(GIF_SCREEN_HEIGHT_AT, little = true)
  val flags = u8(GIF_SCREEN_FLAGS_AT)
  var at = GIF_HEADER_SIZE
  if (flags and GIF_TABLE_FLAG != 0) at += GIF_COLOUR_BYTES * (2 shl (flags and GIF_TABLE_SIZE_BITS))
  var transparent = false
  while (true) {
    when (u8(at)) {
      GIF_EXTENSION -> {
        if (u8(at + 1) == GIF_GRAPHIC_CONTROL) transparent = u8(at + GIF_CONTROL_FLAGS_AT) and GIF_TRANSPARENT_FLAG != 0
        at = skipGifBlocks(at + 2)
      }
      GIF_IMAGE -> {
        val left = u16(at + 1, little = true)
        val top = u16(at + 3, little = true)
        val width = u16(at + 5, little = true)
        val height = u16(at + 7, little = true)
        return transparent || left > 0 || top > 0 || left + width < screenWidth || top + height < screenHeight
      }
      else -> {
        return false
      }
    }
  }
}

private suspend fun PictureWalk.skipGifBlocks(from: Long): Long {
  var at = from
  while (true) {
    val blockSize = u8(at)
    at += 1 + blockSize
    if (blockSize == 0) return at
  }
}

private const val COLOUR_TYPE_AT = 9
private val ALPHA_COLOUR_TYPES = setOf(4, 6)
private const val PNG_LENGTH_SIZE = 4L
private const val PNG_CHUNK_HEADER = 8L
private const val PNG_CHUNK_OVERHEAD = 12L

private const val WEBP_DATA_AT = 20L
private val WEBP_VP8L = fourcc("VP8L")
private const val VP8X_ALPHA_FLAG = 0x10

private const val VP8L_ALPHA_BYTE = 4L
private const val VP8L_ALPHA_BIT = 0x10

private const val GIF_SCREEN_WIDTH_AT = 6L
private const val GIF_SCREEN_HEIGHT_AT = 8L
private const val GIF_SCREEN_FLAGS_AT = 10L
private const val GIF_HEADER_SIZE = 13L
private const val GIF_TABLE_FLAG = 0x80
private const val GIF_TABLE_SIZE_BITS = 7
private const val GIF_COLOUR_BYTES = 3L
private const val GIF_EXTENSION = 0x21
private const val GIF_IMAGE = 0x2C
private const val GIF_GRAPHIC_CONTROL = 0xF9
private const val GIF_CONTROL_FLAGS_AT = 3L
private const val GIF_TRANSPARENT_FLAG = 1
