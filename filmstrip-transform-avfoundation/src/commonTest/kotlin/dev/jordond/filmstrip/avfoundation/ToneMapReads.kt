package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.hdr.Rgb
import dev.jordond.filmstrip.transform.internal.hdr.toneMappedSdr
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoComposition
import platform.AVFoundation.duration
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import platform.CoreImage.kCIImageColorSpace
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.CMTimeSubtract
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
import platform.Foundation.NSNull
import platform.Foundation.NSURL
import kotlin.math.abs

internal class CodeFrame(
  val width: Int,
  val height: Int,
  private val bgra: ByteArray,
  private val rowBytes: Int,
) {
  fun at(
    xFraction: Float,
    yFraction: Float,
  ): Rgb {
    val left = ((width * xFraction).toInt() - READ_SIZE / 2).coerceIn(0, width - READ_SIZE)
    val top = ((height * yFraction).toInt() - READ_SIZE / 2).coerceIn(0, height - READ_SIZE)
    var red = 0.0
    var green = 0.0
    var blue = 0.0
    for (y in top until top + READ_SIZE) {
      for (x in left until left + READ_SIZE) {
        val offset = y * rowBytes + x * BGRA_BYTES
        blue += bgra[offset].toInt() and BYTE_MASK
        green += bgra[offset + 1].toInt() and BYTE_MASK
        red += bgra[offset + 2].toInt() and BYTE_MASK
      }
    }
    val scale = READ_SIZE * READ_SIZE * MAX_CODE
    return Rgb(red / scale, green / scale, blue / scale)
  }

  fun picture(): ShutterPicture =
    ShutterPicture(
      width,
      height,
      FloatArray(width * height * BGRA_BYTES) { index ->
        val pixel = index / BGRA_BYTES
        val offset = pixel / width * rowBytes + pixel % width * BGRA_BYTES
        (bgra[offset + RGBA_IN_BGRA[index % BGRA_BYTES]].toInt() and BYTE_MASK) / MAX_CODE.toFloat()
      },
    )

  private companion object {
    val RGBA_IN_BGRA = intArrayOf(2, 1, 0, 3)
    const val READ_SIZE = 16
    const val BGRA_BYTES = 4
    const val BYTE_MASK = 0xFF
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun codeFramesOf(
  path: String,
  count: Int,
): List<CodeFrame> {
  val (reader, output) = readerOf(path, kCVPixelFormatType_32BGRA.toInt())
  val frames = mutableListOf<CodeFrame>()
  try {
    while (frames.size < count) {
      val sample = output.copyNextSampleBuffer() ?: break
      CMSampleBufferGetImageBuffer(sample)?.let { frames += it.toCodeFrame() }
      CFRelease(sample)
    }
  } finally {
    reader.cancelReading()
  }
  return frames
}

@OptIn(ExperimentalForeignApi::class)
private fun readerOf(
  path: String,
  format: Int,
): Pair<AVAssetReader, AVAssetReaderTrackOutput> {
  val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
  val track = asset.tracksWithMediaType(AVMediaTypeVideo).first() as AVAssetTrack
  val output = AVAssetReaderTrackOutput(track = track, outputSettings = mapOf(PIXEL_FORMAT_KEY to format))
  val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: error("no reader for $path")
  reader.addOutput(output)
  reader.startReading().shouldBeTrue()
  return reader to output
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.toCodeFrame(): CodeFrame {
  CVPixelBufferLockBaseAddress(this, kCVPixelBufferLock_ReadOnly)
  try {
    val width = CVPixelBufferGetWidth(this).toInt()
    val height = CVPixelBufferGetHeight(this).toInt()
    val rowBytes = CVPixelBufferGetBytesPerRow(this).toInt()
    val base = CVPixelBufferGetBaseAddress(this)?.reinterpret<UByteVar>() ?: error("no base address")
    return CodeFrame(width, height, ByteArray(rowBytes * height) { base[it].toByte() }, rowBytes)
  } finally {
    CVPixelBufferUnlockBaseAddress(this, kCVPixelBufferLock_ReadOnly)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun renderedFrameOf(
  graph: AvComposition,
  index: Int,
): CodeFrame = renderedFrameOf(graph.composition, graph.videoComposition, index)

@OptIn(ExperimentalForeignApi::class)
internal fun renderedFramesOf(
  graph: AvComposition,
  slots: Iterable<Int>,
  from: CValue<CMTime>? = null,
): Map<Int, CodeFrame> {
  val output =
    AVAssetReaderVideoCompositionOutput.assetReaderVideoCompositionOutputWithVideoTracks(
      graph.composition.tracksWithMediaType(AVMediaTypeVideo),
      videoSettings = mapOf(PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt()),
    )
  output.videoComposition = graph.videoComposition
  val reader = AVAssetReader.assetReaderWithAsset(graph.composition, error = null) ?: error("no reader for the graph")
  from?.let { reader.timeRange = CMTimeRangeMake(it, CMTimeSubtract(graph.composition.duration, it)) }
  reader.addOutput(output)
  reader.startReading().shouldBeTrue()
  val frames = mutableMapOf<Int, CodeFrame>()
  try {
    for (slot in 0..slots.max()) {
      val sample = output.copyNextSampleBuffer() ?: error("the graph ended before frame $slot")
      if (slot in slots) CMSampleBufferGetImageBuffer(sample)?.let { frames[slot] = it.toCodeFrame() }
      CFRelease(sample)
    }
  } finally {
    reader.cancelReading()
  }
  return frames
}

@OptIn(ExperimentalForeignApi::class)
internal fun renderedFrameOf(
  asset: AVAsset,
  composition: AVVideoComposition?,
  index: Int,
): CodeFrame {
  val output =
    AVAssetReaderVideoCompositionOutput.assetReaderVideoCompositionOutputWithVideoTracks(
      asset.tracksWithMediaType(AVMediaTypeVideo),
      videoSettings = mapOf(PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt()),
    )
  output.videoComposition = composition
  val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: error("no reader for the graph")
  reader.addOutput(output)
  reader.startReading().shouldBeTrue()
  try {
    repeat(index) { output.copyNextSampleBuffer()?.let(::CFRelease) ?: error("the graph ended before frame $index") }
    val sample = output.copyNextSampleBuffer() ?: error("the graph ended before frame $index")
    try {
      return CMSampleBufferGetImageBuffer(sample)?.toCodeFrame() ?: error("no image buffer at frame $index")
    } finally {
      CFRelease(sample)
    }
  } finally {
    reader.cancelReading()
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun <T> firstFrameOf(
  path: String,
  read: (CVPixelBufferRef) -> T,
): T {
  val (reader, output) = readerOf(path, kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange.toInt())
  val sample = output.copyNextSampleBuffer() ?: error("no sample in $path")
  try {
    return read(CMSampleBufferGetImageBuffer(sample) ?: error("no image buffer in $path"))
  } finally {
    CFRelease(sample)
    reader.cancelReading()
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun signalAtCentreOf(path: String): Rgb {
  val (reader, output) = readerOf(path, kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange.toInt())
  val sample = output.copyNextSampleBuffer() ?: error("no sample in $path")
  try {
    val buffer = CMSampleBufferGetImageBuffer(sample) ?: error("no image buffer in $path")
    val image = CIImage.imageWithCVPixelBuffer(buffer, options = mapOf(kCIImageColorSpace to NSNull()))
    return image.pixelAtCentre(space = null)
  } finally {
    CFRelease(sample)
    reader.cancelReading()
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.pixelAtCentre(space: platform.CoreGraphics.CGColorSpaceRef?): Rgb {
  val texel = FloatArray(TEXEL)
  val (x, y) = extent.useContents { origin.x + size.width / 2.0 to origin.y + size.height / 2.0 }
  texel.usePinned { pinned ->
    CIContext().render(
      this,
      toBitmap = pinned.addressOf(0),
      rowBytes = (TEXEL * Float.SIZE_BYTES).toLong(),
      bounds = CGRectMake(x, y, 1.0, 1.0),
      format = kCIFormatRGBAf,
      colorSpace = space,
    )
  }
  return Rgb(texel[0].toDouble(), texel[1].toDouble(), texel[2].toDouble())
}

internal fun assertCodes(
  actual: Rgb,
  expected: Rgb,
  label: String,
  tolerance: Double = TONE_MAP_TOLERANCE_CODES,
) {
  withClue("$label read ${actual.inCodes()} against ${expected.inCodes()}") {
    val differences = listOf(actual.r - expected.r, actual.g - expected.g, actual.b - expected.b)
    differences.all { abs(it) * MAX_CODE <= tolerance + CODE_EPSILON }.shouldBeTrue()
  }
}

internal fun curveOfFixture(transfer: HdrTransfer): Rgb =
  toneMappedSdr(transfer, signalAtCentreOf(hdrFixture(transfer)))

private fun Rgb.inCodes(): List<Double> = listOf(r * MAX_CODE, g * MAX_CODE, b * MAX_CODE)

internal const val TONE_MAP_TOLERANCE_CODES = 2.0

internal const val WRITTEN_COLOUR_CODES = 5.0

internal const val WRITTEN_LUMA_CODES = 1.5

private const val MAX_CODE = 255.0
private const val CODE_EPSILON = 1e-9
private const val TEXEL = 4
