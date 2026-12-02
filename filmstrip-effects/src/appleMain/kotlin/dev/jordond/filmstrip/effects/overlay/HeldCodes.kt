package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.picture.PictureCrop
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGImageRetain
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIImage
import platform.CoreImage.kCIImageColorSpace
import platform.Foundation.NSMutableDictionary
import platform.Foundation.NSNull
import platform.Foundation.setValue
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceGetPrimaryImageIndex
import platform.ImageIO.CGImageSourceRef
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.Cleaner
import kotlin.native.ref.createCleaner

internal fun bytesOf(
  rowBytes: Long,
  rows: Long,
): Long? {
  if (rowBytes < 0 || rows < 0) return null
  if (rows != 0L && rowBytes > Long.MAX_VALUE / rows) return null
  return rowBytes * rows
}

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
internal class HeldCodes(
  val image: CIImage,
  val bytes: Long?,
  val bitmap: CGImageRef? = null,
) {
  private val retained: Cleaner? =
    bitmap?.let { held ->
      CGImageRetain(held)
      createCleaner(held, ::CGImageRelease)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun HeldCodes.cutTo(crop: PictureCrop): HeldCodes? {
  val bitmap = bitmap ?: return null
  val (width, height) = crop.size.width.toDouble() to crop.size.height.toDouble()
  val rect = CGRectMake(crop.left.toDouble(), crop.top.toDouble(), width, height)
  val cut = CGImageCreateWithImageInRect(bitmap, rect) ?: return null
  val codes = HeldCodes(CIImage.imageWithCGImage(cut, unmanagedOptions()), bytes, cut)
  CGImageRelease(cut)
  return codes
}

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageRef.heldCodes(): HeldCodes =
  HeldCodes(
    CIImage.imageWithCGImage(this, unmanagedOptions()),
    bytesOf(CGImageGetBytesPerRow(this).toLong(), CGImageGetHeight(this).toLong()),
    this,
  )

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageSourceRef.decodedBytes(): Long? {
  val image = CGImageSourceCreateImageAtIndex(this, CGImageSourceGetPrimaryImageIndex(this), null) ?: return null
  val bytes = bytesOf(CGImageGetBytesPerRow(image).toLong(), CGImageGetHeight(image).toLong())
  CGImageRelease(image)
  return bytes
}

@Suppress("CAST_NEVER_SUCCEEDS", "UNCHECKED_CAST")
@OptIn(ExperimentalForeignApi::class)
internal fun unmanagedOptions(): Map<Any?, *> {
  val options = NSMutableDictionary()
  kCIImageColorSpace?.let { options.setValue(NSNull.`null`(), forKey = it) }
  return options as Map<Any?, *>
}
