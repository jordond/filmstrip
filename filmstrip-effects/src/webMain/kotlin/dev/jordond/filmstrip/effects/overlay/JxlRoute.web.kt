@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.createImageBitmap
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.jpegXlBitDepth
import dev.jordond.filmstrip.picture.pictureColorFromDecodedCicp
import dev.jordond.filmstrip.picture.pictureExtentOf
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.get

internal suspend fun jxlPicture(bytes: ByteArray): OverlayDecode? {
  if (!isJpegXl(bytes)) return null
  val declared = pictureExtentOf(bytes)
  declaredExtentRefusal(declared)?.let { return OverlayDecode.Refused(it) }
  val reduced = if ((jpegXlBitDepth(bytes) ?: EIGHT_BITS) > EIGHT_BITS) listOf(BROWSER_JXL_EIGHT_BITS) else emptyList()
  val read = if (imageDecoderSupports(JXL_TYPE)) awaitCatching { namedCodes(bytes, declared) } else null
  (read?.exceptionOrNull() as? FrameRefused)?.let { return OverlayDecode.Refused(it.reason) }
  val named = read?.getOrNull()
  if (named != null) {
    return OverlayDecode.Decoded(OverlayPicture(OverlaySource.Codes(named.codes), named.size, named.color, reduced))
  }
  val bitmap = createImageBitmap(blobOf(bytes, JXL_TYPE), JSON.parse(CONVERTED_BITMAP)).await()
  bitmap.refusalWithin(declared)?.let { return OverlayDecode.Refused(it) }
  val picture =
    OverlayPicture(
      OverlaySource.Image(bitmap),
      Size(bitmap.width, bitmap.height),
      null,
      listOf(BROWSER_JXL_COLOUR_UNNAMED) + reduced,
    )
  return OverlayDecode.Decoded(picture)
}

private class NamedCodes(
  val codes: ByteArray,
  val size: Size,
  val color: PictureColor?,
)

private suspend fun namedCodes(
  bytes: ByteArray,
  declared: Size?,
): NamedCodes? {
  val init = JSON.parse<ImageDecoderInit>("{}")
  init.data = blobOf(bytes, JXL_TYPE).arrayBuffer().await()
  init.type = JXL_TYPE
  val decoder = newImageDecoder(init)
  try {
    val frame = decoder.decode().await().image
    try {
      frame.requireWithin(declared)
      val blueFirst = BLUE_FIRST[frame.format?.toString()] ?: return null
      val space = frame.colorSpace
      val primaries = PRIMARIES[space.primaries?.toString()] ?: return null
      val transfer = TRANSFERS[space.transfer?.toString()] ?: return null
      val matrix = MATRICES[space.matrix?.toString()] ?: return null
      val fullRange = space.fullRange?.toBoolean() ?: return null
      val width = frame.visibleRect.width
      val height = frame.visibleRect.height
      val destination = ReadBytes(frame.allocationSize())
      val plane = frame.copyTo(destination).await()[0] ?: return null
      val stored = destination.buffer.toByteArray()
      val codes = ByteArray(width * height * TEXEL_BYTES)
      for (row in 0 until height) {
        for (column in 0 until width) {
          val from = plane.offset + row * plane.stride + column * TEXEL_BYTES
          val to = (row * width + column) * TEXEL_BYTES
          codes[to] = stored[from + if (blueFirst) 2 else 0]
          codes[to + 1] = stored[from + 1]
          codes[to + 2] = stored[from + if (blueFirst) 0 else 2]
          codes[to + ALPHA] = OPAQUE
        }
      }
      return NamedCodes(codes, Size(width, height), pictureColorFromDecodedCicp(primaries, transfer, matrix, fullRange))
    } finally {
      frame.close()
    }
  } finally {
    decoder.close()
  }
}

internal val BROWSER_JXL_COLOUR_UNNAMED: Degradation =
  Degradation(
    DegradationReason.ColorSpaceConverted,
    "This browser does not name the colour space of a JPEG XL it decodes, so the picture is converted to sRGB by the " +
      "browser and colours outside sRGB are clipped.",
  )

internal val BROWSER_JXL_EIGHT_BITS: Degradation =
  Degradation(
    DegradationReason.PrecisionReduced,
    "This browser decodes a JPEG XL into eight bits a channel, so a picture stored deeper loses the steps between " +
      "eight-bit codes.",
  )

private val BLUE_FIRST = mapOf("BGRX" to true, "RGBX" to false)

private val PRIMARIES = mapOf("bt709" to 1, "bt470bg" to 5, "smpte170m" to 6, "bt2020" to 9, "smpte432" to 12)

private val TRANSFERS =
  mapOf("bt709" to 1, "smpte170m" to 6, "linear" to 8, "iec61966-2-1" to 13, "pq" to 16, "hlg" to 18)

private val MATRICES = mapOf("rgb" to 0, "bt709" to 1, "bt470bg" to 5, "smpte170m" to 6, "bt2020-ncl" to 9)

private const val JXL_TYPE = "image/jxl"
private const val CONVERTED_BITMAP = """{"imageOrientation":"none","premultiplyAlpha":"none"}"""
private const val EIGHT_BITS = 8
private const val TEXEL_BYTES = 4
private const val ALPHA = 3
private const val OPAQUE: Byte = -1
