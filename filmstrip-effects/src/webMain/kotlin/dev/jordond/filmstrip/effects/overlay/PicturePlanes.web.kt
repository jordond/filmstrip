@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureFrameOf
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.picture.upsampledChroma
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsBoolean
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.js.get
import kotlin.math.roundToInt

internal var imageDecoderSupports: suspend (String) -> Boolean = { type ->
  awaitCatching { ImageDecoderStatics.isTypeSupported(type).await().toBoolean() }.getOrDefault(false)
}

internal suspend fun deepAvifPicture(bytes: ByteArray): OverlayDecode? {
  val coding = deepAvifCoding(bytes) ?: return null
  if (!imageDecoderSupports(AVIF_TYPE)) return null
  val read = awaitCatching { readPlanes(bytes) }
  (read.exceptionOrNull() as? FrameRefused)?.let { return OverlayDecode.Refused(it.reason) }
  val planes = read.getOrNull() ?: return null
  if (planes.depth != coding.bitDepth) return null
  val stored = Size(planes.width, planes.height)
  val crop = pictureCropOf(bytes)?.takeUnless { it.keepsAll(stored) }
  if (crop != null && !crop.liesWithin(stored)) return OverlayDecode.Refused(crop.refusalFor(stored))
  val evaluator = coding.reading.evaluator(planes.depth, coding.fullRange)
  val blue = upsampledChroma(planes.blue, planes.chromaWidth, planes.chromaHeight, planes.width, planes.height)
  val red = upsampledChroma(planes.red, planes.chromaWidth, planes.chromaHeight, planes.width, planes.height)
  val kept = crop?.size ?: stored
  val samples = ShortArray(kept.width * kept.height * SAMPLES_PER_TEXEL)
  val rgb = DoubleArray(RGB_SAMPLES)
  for (row in 0 until kept.height) {
    for (column in 0 until kept.width) {
      val source = ((crop?.top ?: 0) + row) * planes.width + (crop?.left ?: 0) + column
      evaluator.rgb(planes.luma[source], blue[source], red[source], rgb)
      val texel = (row * kept.width + column) * SAMPLES_PER_TEXEL
      for (channel in 0 until RGB_SAMPLES) samples[texel + channel] = (rgb[channel] * TOP_SAMPLE).roundToInt().toShort()
      samples[texel + RGB_SAMPLES] = TOP_SAMPLE.toShort()
    }
  }
  val (size, upright) = pictureOrientationOf(bytes).laidOut(kept, samples)
  return OverlayDecode.Decoded(OverlayPicture(OverlaySource.Samples(upright), size, pictureColor(bytes)))
}

internal class DecodedPlanes(
  val depth: Int,
  val width: Int,
  val height: Int,
  val luma: IntArray,
  val blue: IntArray,
  val red: IntArray,
  val chromaWidth: Int,
  val chromaHeight: Int,
)

private suspend fun readPlanes(bytes: ByteArray): DecodedPlanes? {
  val declared = pictureFrameOf(bytes)
  declaredExtentRefusal(declared, texelBytes = TILE_CONVERSION_TEXEL_BYTES)?.let { throw FrameRefused(it) }
  val init = JSON.parse<ImageDecoderInit>("{}")
  init.data = blobOf(bytes, AVIF_TYPE).arrayBuffer().await()
  init.type = AVIF_TYPE
  val decoder = newImageDecoder(init)
  try {
    val frame = decoder.decode().await().image
    try {
      frame.requireWithin(declared, texelBytes = TILE_CONVERSION_TEXEL_BYTES)
      return frame.planes()
    } finally {
      frame.close()
    }
  } finally {
    decoder.close()
  }
}

internal suspend fun DecodedFrame.planes(): DecodedPlanes? {
  val layout = format?.toString()?.let { FRAME_FORMATS[it] } ?: return null
  val width = visibleRect.width
  val height = visibleRect.height
  val chromaWidth = if (layout.halfWidth) (width + 1) / 2 else width
  val chromaHeight = if (layout.halfHeight) (height + 1) / 2 else height
  val destination = ReadBytes(allocationSize())
  val planes = copyTo(destination).await()
  val stored = destination.buffer.toByteArray()
  val chroma = Size(chromaWidth, chromaHeight)
  val luma = planes[0] ?: return null
  val lumaSamples = samplesOf(stored, luma.offset, luma.stride, Size(width, height), layout.sampleBytes, 1, 0)
  val first = planes[1] ?: return null
  if (layout.interleaved) {
    val blue = samplesOf(stored, first.offset, first.stride, chroma, layout.sampleBytes, 2, 0)
    val red = samplesOf(stored, first.offset, first.stride, chroma, layout.sampleBytes, 2, 1)
    return DecodedPlanes(layout.depth, width, height, lumaSamples, blue, red, chromaWidth, chromaHeight)
  }
  val second = planes[2] ?: return null
  val blue = samplesOf(stored, first.offset, first.stride, chroma, layout.sampleBytes, 1, 0)
  val red = samplesOf(stored, second.offset, second.stride, chroma, layout.sampleBytes, 1, 0)
  return DecodedPlanes(layout.depth, width, height, lumaSamples, blue, red, chromaWidth, chromaHeight)
}

private fun samplesOf(
  stored: ByteArray,
  offset: Int,
  stride: Int,
  size: Size,
  sampleBytes: Int,
  interleave: Int,
  lane: Int,
): IntArray {
  val samples = IntArray(size.width * size.height)
  for (row in 0 until size.height) {
    for (column in 0 until size.width) {
      val at = offset + row * stride + (column * interleave + lane) * sampleBytes
      val low = stored[at].toInt() and BYTE_MASK
      val high = if (sampleBytes == 2) stored[at + 1].toInt() and BYTE_MASK else 0
      samples[row * size.width + column] = low or (high shl Byte.SIZE_BITS)
    }
  }
  return samples
}

private class FrameLayout(
  val depth: Int,
  val halfWidth: Boolean,
  val halfHeight: Boolean,
  val interleaved: Boolean = false,
) {
  val sampleBytes: Int get() = if (depth > EIGHT_BITS) 2 else 1
}

private val FRAME_FORMATS =
  mapOf(
    "NV12" to FrameLayout(8, halfWidth = true, halfHeight = true, interleaved = true),
    "I420" to FrameLayout(8, halfWidth = true, halfHeight = true),
    "I422" to FrameLayout(8, halfWidth = true, halfHeight = false),
    "I444" to FrameLayout(8, halfWidth = false, halfHeight = false),
    "I420P10" to FrameLayout(10, halfWidth = true, halfHeight = true),
    "I420P12" to FrameLayout(12, halfWidth = true, halfHeight = true),
    "I422P10" to FrameLayout(10, halfWidth = true, halfHeight = false),
    "I422P12" to FrameLayout(12, halfWidth = true, halfHeight = false),
    "I444P10" to FrameLayout(10, halfWidth = false, halfHeight = false),
    "I444P12" to FrameLayout(12, halfWidth = false, halfHeight = false),
  )

internal external interface ImageDecoder : JsAny {
  fun decode(): Promise<DecodedImage>

  fun close()
}

@JsName("ImageDecoder")
internal external class BrowserImageDecoder(
  init: ImageDecoderInit,
) : ImageDecoder {
  override fun decode(): Promise<DecodedImage>

  override fun close()
}

internal var newImageDecoder: (ImageDecoderInit) -> ImageDecoder = { init -> BrowserImageDecoder(init) }

@JsName("ImageDecoder")
internal external object ImageDecoderStatics : JsAny {
  fun isTypeSupported(type: String): Promise<JsBoolean>
}

internal external interface ImageDecoderInit : JsAny {
  var data: JsAny

  var type: String
}

internal external interface DecodedImage : JsAny {
  val image: DecodedFrame
}

internal external interface DecodedFrame : JsAny {
  val format: JsString?

  val visibleRect: FrameRect

  val colorSpace: FrameColorSpace

  val timestamp: Double

  val codedWidth: Int

  val codedHeight: Int

  val displayWidth: Int

  val displayHeight: Int

  fun allocationSize(): Int

  fun allocationSize(options: JsAny): Int

  fun copyTo(destination: ReadBytes): Promise<JsArray<FramePlane>>

  fun copyTo(
    destination: ReadBytes,
    options: JsAny,
  ): Promise<JsArray<FramePlane>>

  fun close()
}

internal external interface FrameColorSpace : JsAny {
  val primaries: JsString?

  val transfer: JsString?

  val matrix: JsString?

  val fullRange: JsBoolean?
}

internal external interface FrameRect : JsAny {
  val width: Int

  val height: Int
}

internal external interface FramePlane : JsAny {
  val offset: Int

  val stride: Int
}

private const val AVIF_TYPE = "image/avif"
private const val EIGHT_BITS = 8
private const val SAMPLES_PER_TEXEL = 4
private const val RGB_SAMPLES = 3
private const val BYTE_MASK = 0xFF
