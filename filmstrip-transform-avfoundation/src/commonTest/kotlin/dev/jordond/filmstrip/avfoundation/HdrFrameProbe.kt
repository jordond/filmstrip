package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.writer.videoReaderSettings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGColorSpaceExtendedLinearITUR_2020
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMTimePositiveInfinity
import platform.CoreVideo.CVPixelBufferGetBaseAddressOfPlane
import platform.CoreVideo.CVPixelBufferGetBytesPerRowOfPlane
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.Foundation.NSURL
import kotlin.time.Duration

internal class HdrFrameProbe(
  private val width: Int,
  private val height: Int,
  private val pixels: FloatArray,
  private val luma: IntArray,
  private val chroma: IntArray,
) {
  fun nitsAt(
    xFraction: Float,
    yFraction: Float,
  ): List<Float> {
    val x = (width * xFraction).toInt().coerceIn(0, width - 1)
    val y = (height * yFraction).toInt().coerceIn(0, height - 1)
    val offset = (y * width + x) * CHANNELS

    return List(3) { pixels[offset + it] * HDR_DISPLAY_UNIT_NITS }
  }

  fun codesAt(
    xFraction: Float,
    yFraction: Float,
  ): List<Int> {
    val x = (width * xFraction).toInt().coerceIn(0, width - 1)
    val y = (height * yFraction).toInt().coerceIn(0, height - 1)
    val pair = ((y / 2) * chromaWidthOf(width) + x / 2) * 2

    return listOf(luma[y * width + x], chroma[pair], chroma[pair + 1])
  }

  fun codesAround(
    xFraction: Float,
    yFraction: Float,
    radius: Int,
  ): List<List<Int>> {
    val cx = (width * xFraction).toInt().coerceIn(0, width - 1)
    val cy = (height * yFraction).toInt().coerceIn(0, height - 1)
    val xs = (cx - radius).coerceAtLeast(0)..(cx + radius).coerceAtMost(width - 1)
    val ys = (cy - radius).coerceAtLeast(0)..(cy + radius).coerceAtMost(height - 1)

    return ys.flatMap { y ->
      xs.map { x ->
        val pair = ((y / 2) * chromaWidthOf(width) + x / 2) * 2
        listOf(luma[y * width + x], chroma[pair], chroma[pair + 1])
      }
    }
  }

  private companion object {
    const val CHANNELS = 4
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun hdrFrameOf(
  path: String,
  at: Duration = Duration.ZERO,
): HdrFrameProbe? {
  val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
  val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
  val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: return null
  val output =
    AVAssetReaderTrackOutput(
      track = track,
      outputSettings = videoReaderSettings(encodesHdr = true),
    )
  reader.addOutput(output)
  if (at > Duration.ZERO) {
    reader.timeRange = CMTimeRangeMake(start = at.toCMTime(), duration = kCMTimePositiveInfinity.readValue())
  }
  if (!reader.startReading()) return null

  val sample = output.copyNextSampleBuffer() ?: return null
  val buffer = CMSampleBufferGetImageBuffer(sample) ?: return null
  val probe = buffer.hdrProbe()
  reader.cancelReading()
  return probe
}

@OptIn(ExperimentalForeignApi::class)
internal fun CVPixelBufferRef.hdrProbe(): HdrFrameProbe? {
  val buffer = this
  val image = CIImage.imageWithCVPixelBuffer(buffer)
  val extent = image.extent().useContents { size.width.toInt() to size.height.toInt() }
  val (width, height) = extent
  val pixels = FloatArray(width * height * CHANNELS)

  val chromaWidth = chromaWidthOf(width)
  val luma = IntArray(width * height)
  val chroma = IntArray(chromaWidth * ((height + 1) / 2) * 2)
  CVPixelBufferLockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
  try {
    val lumaPlane = CVPixelBufferGetBaseAddressOfPlane(buffer, 0u)?.reinterpret<UShortVar>() ?: return null
    val chromaPlane = CVPixelBufferGetBaseAddressOfPlane(buffer, 1u)?.reinterpret<UShortVar>() ?: return null
    val lumaStride = CVPixelBufferGetBytesPerRowOfPlane(buffer, 0u).toInt() / Short.SIZE_BYTES
    val chromaStride = CVPixelBufferGetBytesPerRowOfPlane(buffer, 1u).toInt() / Short.SIZE_BYTES

    luma.indices.forEach { luma[it] = lumaPlane[it / width * lumaStride + it % width].toInt() shr CODE_SHIFT }
    chroma.indices.forEach {
      val pair = it / 2
      val offset = pair / chromaWidth * chromaStride + pair % chromaWidth * 2 + it % 2
      chroma[it] = chromaPlane[offset].toInt() shr CODE_SHIFT
    }
  } finally {
    CVPixelBufferUnlockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
  }

  val colorSpace = CGColorSpaceCreateWithName(kCGColorSpaceExtendedLinearITUR_2020)
  try {
    pixels.usePinned { pinned ->
      CIContext().render(
        image,
        toBitmap = pinned.addressOf(0),
        rowBytes = (width * CHANNELS * Float.SIZE_BYTES).toLong(),
        bounds = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
        format = kCIFormatRGBAf,
        colorSpace = colorSpace,
      )
    }
  } finally {
    CGColorSpaceRelease(colorSpace)
  }

  return HdrFrameProbe(width, height, pixels, luma, chroma)
}

internal const val HDR_DISPLAY_UNIT_NITS: Float = 203f

private fun chromaWidthOf(width: Int): Int = (width + 1) / 2

private const val CHANNELS = 4

private const val CODE_SHIFT = 6
