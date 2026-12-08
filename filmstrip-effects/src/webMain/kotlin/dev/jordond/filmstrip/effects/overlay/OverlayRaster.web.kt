@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.media.FetchResponse
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.createImageBitmap
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureContainerOf
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureFrameOf
import dev.jordond.filmstrip.picture.pictureWithoutOrientationTag
import dev.jordond.filmstrip.picture.png.PngExtent
import dev.jordond.filmstrip.picture.png.pngExtent
import dev.jordond.filmstrip.picture.png.pngSamples
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal sealed interface OverlayDecode {
  class Decoded(
    val picture: OverlayPicture,
  ) : OverlayDecode

  class Refused(
    val message: String,
  ) : OverlayDecode

  class Animated(
    val atlas: AnimatedAtlas,
  ) : OverlayDecode

  data object Undecodable : OverlayDecode
}

internal class OverlayImages(
  private val ceiling: Long = PICTURE_PEAK_CEILING,
  val patience: Duration = PICTURE_FETCH_TIMEOUT,
) {
  private val entries = LinkedHashMap<ImageSource, OverlayDecode>()

  suspend fun preload(source: ImageSource) {
    if (source is ImageSource.Bytes && source in entries) {
      touch(source)
      return
    }
    val decoded = decode(source, ceiling, patience)
    entries.remove(source)
    entries[source] = decoded
    if (entries.size > CAPACITY) entries.remove(entries.keys.first())
  }

  operator fun contains(source: ImageSource): Boolean = source in entries

  operator fun get(source: ImageSource): OverlayDecode? = touch(source)

  private fun touch(source: ImageSource): OverlayDecode? {
    val decoded = entries.remove(source) ?: return null
    entries[source] = decoded
    return decoded
  }

  private companion object {
    const val CAPACITY = 16
  }
}

internal suspend fun preloadOverlays(
  composition: Composition,
  images: OverlayImages,
) {
  val effects = overlayEffectsOf(composition)

  effects
    .filterIsInstance<ImageOverlay>()
    .map { it.image }
    .distinct()
    .forEach { images.preload(it) }

  val fonts = globalThis.fonts ?: globalThis.document?.fonts ?: return
  effects
    .filterIsInstance<TextOverlay>()
    .map { fontOf(it.style.weight, CAP_PROBE_SIZE, familyOf(it.style)) }
    .distinct()
    .forEach { font ->
      awaitCatching { withinPatience(images.patience) { fonts.load(font).await().let {} } }
    }
}

internal fun ImageSource.named(): String =
  when (val arm = this) {
    is ImageSource.Path -> "the image at ${arm.path}"
    is ImageSource.Uri -> "the image at ${describe()}"
    is ImageSource.Bytes -> "the ${arm.size}-byte image"
  }

internal suspend fun decode(
  source: ImageSource,
  ceiling: Long,
  patience: Duration,
  maxSide: Int = Int.MAX_VALUE,
): OverlayDecode =
  awaitCatching {
    when (val arm = source) {
      is ImageSource.Path -> OverlayDecode.Undecodable
      is ImageSource.Uri -> fetchedPicture(arm, ceiling, patience, maxSide)
      is ImageSource.Bytes -> pictureOf(arm.unsafeBytes(), ceiling, maxSide)
    }
  }.getOrDefault(OverlayDecode.Undecodable)

private suspend fun fetchedPicture(
  source: ImageSource.Uri,
  ceiling: Long,
  patience: Duration,
  maxSide: Int,
): OverlayDecode {
  val request = AbortController()
  val fetched =
    try {
      withinPatience(patience) { fetchBytes(source, request, ceiling) }
    } finally {
      request.abort()
    }
  return when (fetched) {
    null -> OverlayDecode.Refused(fetchTimedOut(source, patience))
    is FetchedBytes.Read -> pictureOf(fetched.bytes, ceiling, maxSide)
    is FetchedBytes.Stopped -> fetched.answer
  }
}

private suspend fun fetchBytes(
  source: ImageSource.Uri,
  request: AbortController,
  ceiling: Long,
): FetchedBytes {
  val options = JSON.parse<FetchOptions>(REVALIDATED_FETCH)
  options.signal = request.signal
  val response = fetch(source.uri, options).await()
  if (!response.ok) return FetchedBytes.Stopped(OverlayDecode.Undecodable)
  val blob = response.blob().await()
  if (blob.size > ceiling) return FetchedBytes.Stopped(OverlayDecode.Refused(pictureTooLargeToRead(source, ceiling)))
  return FetchedBytes.Read(blob.arrayBuffer().await().toByteArray())
}

private sealed interface FetchedBytes {
  class Read(
    val bytes: ByteArray,
  ) : FetchedBytes

  class Stopped(
    val answer: OverlayDecode,
  ) : FetchedBytes
}

internal suspend fun <T : Any> withinPatience(
  patience: Duration,
  wait: suspend () -> T,
): T? = withContext(Dispatchers.Default) { withTimeoutOrNull(patience) { wait() } }

private fun fetchTimedOut(
  source: ImageSource,
  patience: Duration,
): String =
  "${source.named()} could not be fetched within $patience, so nothing could be drawn from it. Check that the server " +
    "answers, or pass the picture as bytes."

private suspend fun pictureOf(
  bytes: ByteArray,
  ceiling: Long,
  maxSide: Int,
): OverlayDecode {
  animatedAtlasOf(bytes, ceiling)?.let { return it }
  val orientation = orientationLeftOf(bytes)
  val fit = textureFitOf(bytes, maxSide)
  val png = pictureContainerOf(bytes) == PictureContainer.Png
  val extent = if (png) pngExtent(bytes) else null
  if (extent != null) {
    val peak = pngPeakBytes(extent)
    if (peak == null || peak > ceiling) return OverlayDecode.Refused(tooLargeToDecode(extent, peak, ceiling))
  }
  if (fit == null && png) {
    if (extent == null) return OverlayDecode.Undecodable
    val samples = pngSamples(bytes, ceiling) ?: return OverlayDecode.Undecodable
    val (size, rgba) = orientation.laidOut(Size(samples.width, samples.height), samples.rgba)
    return OverlayDecode.Decoded(OverlayPicture(OverlaySource.Samples(rgba), size, pictureColor(bytes)))
  }
  deepAvifPicture(bytes)?.let { return it }
  heicPicture(bytes)?.let { return it }
  jxlPicture(bytes)?.let { return it }
  val route =
    when (val route = avifRouteOf(bytes)) {
      is PictureRoute.Refused -> return OverlayDecode.Refused(route.message)
      is PictureRoute.Decoded -> route
      is PictureRoute.Evaluated -> return evaluatedPicture(bytes, route, orientation, fit)
    }
  val declared = pictureFrameOf(bytes)
  declaredExtentRefusal(declared)?.let { return OverlayDecode.Refused(it) }
  val bitmap = bitmapOf(route.bytes, fit?.size)
  bitmap.refusalWithin(declared)?.let { return OverlayDecode.Refused(it) }
  val cut = bitmap.clapCut(pictureCropOf(bytes))
  if (cut != null && !cut.liesWithin(Size(bitmap.width, bitmap.height))) return clapRefused(bitmap, cut)
  val size = cut?.size ?: Size(bitmap.width, bitmap.height)
  val source =
    if (cut == null) {
      OverlaySource.Image(bitmap)
    } else {
      OverlaySource.Codes(codesOf(bitmap, cut).also { bitmap.close() } ?: return OverlayDecode.Undecodable)
    }
  val limits = route.limits + listOfNotNull(fit?.limit)
  return OverlayDecode.Decoded(OverlayPicture(source, size, pictureColor(bytes), limits, orientation))
}

private suspend fun evaluatedPicture(
  bytes: ByteArray,
  route: PictureRoute.Evaluated,
  orientation: PictureOrientation,
  fit: TextureFit?,
): OverlayDecode {
  val declared = pictureFrameOf(bytes)
  declaredExtentRefusal(declared)?.let { return OverlayDecode.Refused(it) }
  val bitmap = bitmapOf(route.bytes, fit?.size)
  bitmap.refusalWithin(declared)?.let { return OverlayDecode.Refused(it) }
  val cut = bitmap.clapCut(pictureCropOf(bytes))
  if (cut != null && !cut.liesWithin(Size(bitmap.width, bitmap.height))) return clapRefused(bitmap, cut)
  val stored = cut?.size ?: Size(bitmap.width, bitmap.height)
  val codes = codesOf(bitmap, cut).also { bitmap.close() } ?: return OverlayDecode.Undecodable
  val samples = ShortArray(codes.size)
  val rgb = DoubleArray(RGB_CHANNELS)
  for (texel in codes.indices step RGBA_CHANNELS) {
    val red = codes[texel].toInt() and BYTE_MASK
    val green = codes[texel + 1].toInt() and BYTE_MASK
    val blue = codes[texel + 2].toInt() and BYTE_MASK
    route.evaluator.rgb(green, blue, red, rgb)
    for (channel in 0 until RGB_CHANNELS) samples[texel + channel] = (rgb[channel] * TOP_SAMPLE).roundToInt().toShort()
    samples[texel + ALPHA] = ((codes[texel + ALPHA].toInt() and BYTE_MASK) * EIGHT_BIT_STEP).toShort()
  }
  val (size, rgba) = orientation.laidOut(stored, samples)
  val limits = listOfNotNull(fit?.limit)
  return OverlayDecode.Decoded(OverlayPicture(OverlaySource.Samples(rgba), size, pictureColor(bytes), limits))
}

internal suspend fun bitmapOf(
  bytes: ByteArray,
  fit: Size? = null,
): ImageBitmap =
  createImageBitmap(blobOf(pictureWithoutOrientationTag(bytes), OCTET_STREAM), bitmapOptions(fit)).await()

internal fun clapRefused(
  bitmap: ImageBitmap,
  crop: PictureCrop,
): OverlayDecode = OverlayDecode.Refused(crop.refusalFor(Size(bitmap.width, bitmap.height)))

internal fun pngPeakBytes(extent: PngExtent): Long? =
  extent.decodeBytes?.let { it + extent.width.toLong() * extent.height * RGBA_CHANNELS }

internal fun tooLargeToDecode(
  extent: PngExtent,
  peak: Long?,
  ceiling: Long,
): String {
  val needs = peak?.let { "they need $it" } ?: "they need more than that"
  return "The ${extent.width} by ${extent.height} PNG is too large to draw. Its inflated rows, its sixteen-bit " +
    "samples and the eight-bit bitmap drawn from it must fit in $ceiling bytes, and $needs."
}

internal fun codesOf(
  bitmap: ImageBitmap,
  rect: PictureCrop? = null,
): ByteArray? = straightCodesOf(bitmap, rect)

internal val PICTURE_FETCH_TIMEOUT: Duration = 60.seconds

internal external fun fetch(
  input: String,
  init: JsAny,
): Promise<FetchResponse>

private const val REVALIDATED_FETCH = """{"cache":"no-cache"}"""
private const val OCTET_STREAM = "application/octet-stream"
private const val RGB_CHANNELS = 3
private const val RGBA_CHANNELS = 4
private const val ALPHA = 3
private const val BYTE_MASK = 0xFF
