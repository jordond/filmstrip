package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.color.SD_PRIMARIES
import dev.jordond.filmstrip.color.sdPrimariesToBt709
import dev.jordond.filmstrip.internal.copyFormatDescription
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringGetTypeID
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreMedia.CMFormatDescriptionGetExtension
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreVideo.CVBufferCopyAttachment
import platform.CoreVideo.CVColorPrimariesGetIntegerCodePointForString
import platform.CoreVideo.CVImageBufferRef
import platform.CoreVideo.CVTransferFunctionGetIntegerCodePointForString
import platform.CoreVideo.CVYCbCrMatrixGetIntegerCodePointForString
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
import platform.Foundation.NSDictionary
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.dictionaryWithObject
import platform.Foundation.numberWithUnsignedInt

internal data class SdSourceColor(
  val primaries: Int,
  val transfer: Int,
  val matrix: Int,
) {
  val hasSdPrimaries: Boolean get() = primaries in SD_PRIMARIES

  val hasSdMatrix: Boolean get() = matrix in SD_MATRICES

  val primariesToBt709: DoubleArray? = if (hasSdPrimaries) sdPrimariesToBt709(primaries) else null
}

@OptIn(ExperimentalForeignApi::class)
internal fun AVAsset.sdSourceColor(longestSide: Int): SdSourceColor? {
  val track = tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
  val tagged = track.formatTags()
  val tags =
    when {
      tagged.isComplete -> tagged
      tagged == ColorTags() && longestSide > UNTAGGED_READ_LONGEST_SIDE -> return null
      else -> firstFrameTags(track) ?: return null
    }
  return tags.sdColor()
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAssetTrack.formatTags(): ColorTags {
  val format = copyFormatDescription()
  try {
    return format?.colorTags() ?: ColorTags()
  } finally {
    format?.let(::CFRelease)
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun AVAsset.firstFrameTags(track: AVAssetTrack): ColorTags? {
  val reader = AVAssetReader.assetReaderWithAsset(this, error = null) ?: return null
  val settings =
    NSDictionary.dictionaryWithObject(
      NSNumber.numberWithUnsignedInt(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange),
      forKey = NSString.create(string = PIXEL_FORMAT_KEY),
    )
  val output = AVAssetReaderTrackOutput(track = track, outputSettings = settings)
  if (!reader.canAddOutput(output)) return null
  reader.addOutput(output)
  if (!reader.startReading()) return null
  try {
    val sample = output.copyNextSampleBuffer() ?: return null
    try {
      return CMSampleBufferGetImageBuffer(sample)?.colorTags()
    } finally {
      CFRelease(sample)
    }
  } finally {
    reader.cancelReading()
  }
}

private data class ColorTags(
  val primaries: Int? = null,
  val transfer: Int? = null,
  val matrix: Int? = null,
) {
  val isComplete: Boolean get() = primaries != null && transfer != null && matrix != null

  fun sdColor(): SdSourceColor? {
    val color = SdSourceColor(primaries ?: return null, transfer ?: return null, matrix ?: return null)
    return color.takeIf { it.hasSdPrimaries || it.hasSdMatrix }
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CMFormatDescriptionRef.colorTags(): ColorTags {
  fun read(
    key: CFStringRef?,
    toCode: (CFStringRef?) -> Int,
  ) = CMFormatDescriptionGetExtension(this, key).codePoint(toCode)
  return ColorTags(
    primaries = read(kCVImageBufferColorPrimariesKey, ::CVColorPrimariesGetIntegerCodePointForString),
    transfer = read(kCVImageBufferTransferFunctionKey, ::CVTransferFunctionGetIntegerCodePointForString),
    matrix = read(kCVImageBufferYCbCrMatrixKey, ::CVYCbCrMatrixGetIntegerCodePointForString),
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun CVImageBufferRef.colorTags(): ColorTags {
  fun read(
    key: CFStringRef?,
    toCode: (CFStringRef?) -> Int,
  ): Int? {
    val value = CVBufferCopyAttachment(this, key, null) ?: return null
    try {
      return value.codePoint(toCode)
    } finally {
      CFRelease(value)
    }
  }
  return ColorTags(
    primaries = read(kCVImageBufferColorPrimariesKey, ::CVColorPrimariesGetIntegerCodePointForString),
    transfer = read(kCVImageBufferTransferFunctionKey, ::CVTransferFunctionGetIntegerCodePointForString),
    matrix = read(kCVImageBufferYCbCrMatrixKey, ::CVYCbCrMatrixGetIntegerCodePointForString),
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun CFTypeRef?.codePoint(toCode: (CFStringRef?) -> Int): Int? {
  if (this == null || CFGetTypeID(this) != CFStringGetTypeID()) return null
  return toCode(reinterpret()).takeIf { it != UNSPECIFIED_CODE_POINT }
}

private const val UNSPECIFIED_CODE_POINT = 2

private const val UNTAGGED_READ_LONGEST_SIDE = 1024

private val SD_MATRICES = setOf(5, 6)
