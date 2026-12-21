package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.animated.FrameSamples
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureColorFromDecodedProfile
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureOrientationOf
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFRetain
import platform.CoreGraphics.CGColorSpaceCopyICCData
import platform.CoreGraphics.CGColorSpaceGetNumberOfComponents
import platform.CoreGraphics.CGImageGetColorSpace
import platform.CoreGraphics.CGImageRelease
import platform.CoreImage.CIImage
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceGetType
import platform.ImageIO.CGImageSourceRef
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ImageSource.read(): PictureRead<OverlayPixels> = decodedPicture(encoded())

internal fun ImageSource.encoded(): ByteArray? = encodedRead().bytes

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ImageSource.encodedRead(ceiling: Long = PICTURE_PEAK_CEILING): HeldBytes {
  val url =
    when (val arm = this) {
      is ImageSource.Path -> NSURL.fileURLWithPath(arm.path)
      is ImageSource.Uri -> NSURL.URLWithString(arm.uri)
      is ImageSource.Bytes -> return HeldBytes(arm.unsafeBytes())
    } ?: return HeldBytes(null)
  val tooLarge = HeldBytes(null, pictureTooLargeToRead(this, ceiling))
  if ((url.fileLength() ?: 0L) > ceiling) return tooLarge
  val data = NSData.dataWithContentsOfURL(url, options = 0u, error = null) ?: return HeldBytes(null)
  return if (data.length.toLong() > ceiling) tooLarge else HeldBytes(data.toByteArray())
}

@OptIn(ExperimentalForeignApi::class)
private fun NSURL.fileLength(): Long? {
  if (!fileURL) return null
  val path = path ?: return null
  val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
  return (attributes?.get(NSFileSize) as? NSNumber)?.longLongValue
}

internal fun decodedPicture(
  bytes: ByteArray?,
  asBitmap: Boolean = false,
): PictureRead<OverlayPixels> = bytes?.let { decoded(it, asBitmap) } ?: PictureRead.Unreadable

@OptIn(ExperimentalForeignApi::class)
private fun decoded(
  bytes: ByteArray,
  asBitmap: Boolean,
): PictureRead<OverlayPixels> {
  if (bytes.isEmpty()) return PictureRead.Unreadable
  heifCodedSizeRefusal(bytes)?.let { return PictureRead.Unsupported(it) }
  val original = bytes.nsData()
  val imageIo = original.withImageSource { it.typeIdentifier() } in IMAGE_IO_DECODED
  val route = if (imageIo) imageIoRouteOf(bytes) else explicitRoute(bytes)
  val (data, limits) =
    when (route) {
      is PictureRoute.Refused -> return PictureRead.Unsupported(route.message)
      is PictureRoute.Decoded -> route.bytes.nsData() to route.limits
      is PictureRoute.Evaluated -> route.bytes.nsData() to emptyList()
    }
  val codes = if (route is PictureRoute.Evaluated) data.evaluatedCodes(route) else data.overlayCodes(asBitmap)
  val held =
    when (codes) {
      is PictureRead.Read -> codes.value
      is PictureRead.Unreadable -> return codes
      is PictureRead.Unsupported -> return codes
      is PictureRead.Refused -> return codes
    }
  val crop = pictureCropOf(bytes)
  val stored = held.image.pixelSize()
  if (crop != null && !crop.liesWithin(stored)) return PictureRead.Unsupported(crop.refusalFor(stored))
  val orientation = pictureOrientationOf(bytes)
  val pixels =
    OverlayPixels(held, { colorOf(bytes, original) }, limits = limits, orientation = orientation, crop = crop)
  return PictureRead.Read(pixels)
}

@OptIn(ExperimentalForeignApi::class)
internal fun stillSamplesOf(bytes: ByteArray): FrameSamples? =
  bytes.nsData().withImageSource { source ->
    val held = (source.bitmapCodes() as? PictureRead.Read)?.value ?: return@withImageSource null
    val reader = codeReader ?: return@withImageSource null
    val size = held.image.pixelSize()
    val rgba = ShortArray(size.width * size.height * STILL_SAMPLES)
    StoredBands(held.image, size, reader).forEach { row, band -> band.copyInto(rgba, row * size.width * STILL_SAMPLES) }
    FrameSamples(size.width, size.height, rgba, sixteenBit = false)
  }

private const val STILL_SAMPLES = 4

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ByteArray.nsData(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.overlayCodes(asBitmap: Boolean = false): PictureRead<HeldCodes> =
  withImageSource { source ->
    if (asBitmap || source.typeIdentifier() in IMAGE_IO_DECODED) {
      source.bitmapCodes()
    } else {
      val codes = CIImage.imageWithData(this, unmanagedOptions()) ?: return@withImageSource PictureRead.Unreadable
      PictureRead.Read(HeldCodes(codes, source.decodedBytes()))
    }
  } ?: PictureRead.Unreadable

@OptIn(ExperimentalForeignApi::class)
private fun CGImageSourceRef.typeIdentifier(): String? =
  CGImageSourceGetType(this)?.let { CFBridgingRelease(CFRetain(it)) as? String }

private fun colorOf(
  bytes: ByteArray,
  data: NSData,
): PictureColor? = pictureColor(bytes) ?: data.codestreamColor()

@OptIn(ExperimentalForeignApi::class)
private fun NSData.codestreamColor(): PictureColor? =
  withImageSource { source ->
    if (source.typeIdentifier() != JPEG_XL) return@withImageSource null
    val image = CGImageSourceCreateImageAtIndex(source, 0u, null) ?: return@withImageSource null
    val space = CGImageGetColorSpace(image)
    val channels = CGColorSpaceGetNumberOfComponents(space).toInt()
    val icc = CGColorSpaceCopyICCData(space)
    CGImageRelease(image)
    val profile = icc?.let { CFBridgingRelease(it) as? NSData }?.toByteArray() ?: return@withImageSource null
    pictureColorFromDecodedProfile(profile, channels)
  }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
  val copy = ByteArray(length.toInt())
  if (copy.isNotEmpty()) copy.usePinned { memcpy(it.addressOf(0), bytes, length) }
  return copy
}

private const val JPEG_XL = "public.jpeg-xl"

private val IMAGE_IO_DECODED = setOf("public.heic", "public.heif", "public.heics", "public.avif")
