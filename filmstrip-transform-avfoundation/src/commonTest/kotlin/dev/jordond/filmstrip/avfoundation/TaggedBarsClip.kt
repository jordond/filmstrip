package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_BUFFER_HEIGHT_KEY
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_BUFFER_WIDTH_KEY
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.color.EBU_PRIMARIES
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterInputPixelBufferAdaptor
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoAverageBitRateKey
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoColorPrimariesKey
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoColorPrimaries_SMPTE_C
import platform.AVFoundation.AVVideoColorPropertiesKey
import platform.AVFoundation.AVVideoCompressionPropertiesKey
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoTransferFunctionKey
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_709_2
import platform.AVFoundation.AVVideoWidthKey
import platform.AVFoundation.AVVideoYCbCrMatrixKey
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_601_4
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.transform
import platform.CoreGraphics.CGAffineTransformMakeRotation
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.kCMTimeZero
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferPoolCreatePixelBuffer
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.getBytes
import platform.Foundation.writeToFile
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import kotlin.math.PI

@OptIn(ExperimentalForeignApi::class)
internal fun writeTaggedBars(
  path: String,
  frames: Int,
  primaries: String,
  matrix: String,
  bars: List<Triple<Int, Int, Int>> = BARS,
  width: Int = CLIP_WIDTH,
  height: Int = CLIP_HEIGHT,
  codec: String? = AVVideoCodecTypeH264,
  turned: Boolean = false,
) = writeBars(
  path = path,
  frames = frames,
  width = width,
  height = height,
  bars = bars,
  colorProperties =
    mapOf(
      AVVideoColorPrimariesKey to primaries,
      AVVideoTransferFunctionKey to AVVideoTransferFunction_ITU_R_709_2,
      AVVideoYCbCrMatrixKey to matrix,
    ),
  codec = codec,
  turned = turned,
)

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun writeEbuBars(
  path: String,
  frames: Int,
) {
  writeTaggedBars(path, frames, AVVideoColorPrimaries_SMPTE_C.orEmpty(), AVVideoYCbCrMatrix_ITU_R_601_4.orEmpty())
  val data = NSData.dataWithContentsOfFile(path) ?: error("no file at $path")
  val bytes = ByteArray(data.length.toInt())
  bytes.usePinned { pinned -> data.getBytes(pinned.addressOf(0), data.length) }
  val colr = bytes.indexOfBox("colr")
  check(colr >= 0) { "the writer left no colr box in $path" }
  bytes[colr + COLR_PRIMARIES_OFFSET] = 0
  bytes[colr + COLR_PRIMARIES_OFFSET + 1] = EBU_PRIMARIES.toByte()
  val written = bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
  check(written.writeToFile(path, atomically = true)) { "could not rewrite $path" }
}

private fun ByteArray.indexOfBox(name: String): Int {
  val tag = name.encodeToByteArray()
  return (0..size - tag.size).firstOrNull { at -> tag.indices.all { this[at + it] == tag[it] } } ?: -1
}

@OptIn(ExperimentalForeignApi::class)
internal fun writePatternClip(
  path: String,
  frames: Int,
  width: Int,
  height: Int,
  colourAt: (Int, Int) -> Triple<Int, Int, Int>,
) = writeMovingClip(path, frames, width, height) { _, x, y -> colourAt(x, y) }

@OptIn(ExperimentalForeignApi::class)
internal fun writeMovingClip(
  path: String,
  frames: Int,
  width: Int,
  height: Int,
  frameRate: Int = CLIP_FRAME_RATE,
  turned: Boolean = false,
  colourAt: (Int, Int, Int) -> Triple<Int, Int, Int>,
) = writeFrames(
  path = path,
  frames = frames,
  width = width,
  height = height,
  colourAt = colourAt,
  colorProperties =
    mapOf(
      AVVideoColorPrimariesKey to AVVideoColorPrimaries_ITU_R_709_2,
      AVVideoTransferFunctionKey to AVVideoTransferFunction_ITU_R_709_2,
      AVVideoYCbCrMatrixKey to AVVideoYCbCrMatrix_ITU_R_709_2,
    ),
  turned = turned,
  compression = mapOf(AVVideoAverageBitRateKey to PATTERN_BITRATE),
  frameRate = frameRate,
)

@OptIn(ExperimentalForeignApi::class)
internal fun writeUntaggedBars(
  path: String,
  frames: Int,
  width: Int,
  height: Int,
) = writeBars(path, frames, width, height, BARS, colorProperties = null)

@OptIn(ExperimentalForeignApi::class)
private fun writeBars(
  path: String,
  frames: Int,
  width: Int,
  height: Int,
  bars: List<Triple<Int, Int, Int>>,
  colorProperties: Map<Any?, Any?>?,
  codec: String? = AVVideoCodecTypeH264,
  turned: Boolean = false,
) = writeFrames(path, frames, width, height, { _, x, _ -> bars[x * bars.size / width] }, colorProperties, codec, turned)

@OptIn(ExperimentalForeignApi::class)
private fun writeFrames(
  path: String,
  frames: Int,
  width: Int,
  height: Int,
  colourAt: (Int, Int, Int) -> Triple<Int, Int, Int>,
  colorProperties: Map<Any?, Any?>?,
  codec: String? = AVVideoCodecTypeH264,
  turned: Boolean = false,
  compression: Map<Any?, Any?>? = null,
  frameRate: Int = CLIP_FRAME_RATE,
) {
  NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  val writer =
    AVAssetWriter.assetWriterWithURL(NSURL.fileURLWithPath(path), fileType = AVFileTypeMPEG4, error = null)
      ?: error("no writer for $path")
  val input =
    AVAssetWriterInput(
      mediaType = AVMediaTypeVideo,
      outputSettings =
        buildMap<Any?, Any?> {
          put(AVVideoCodecKey, codec)
          put(AVVideoWidthKey, width)
          put(AVVideoHeightKey, height)
          colorProperties?.let { put(AVVideoColorPropertiesKey, it) }
          compression?.let { put(AVVideoCompressionPropertiesKey, it) }
        },
    )
  input.expectsMediaDataInRealTime = false
  if (turned) input.transform = CGAffineTransformMakeRotation(PI / 2)
  val adaptor =
    AVAssetWriterInputPixelBufferAdaptor(
      assetWriterInput = input,
      sourcePixelBufferAttributes =
        mapOf(
          PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt(),
          PIXEL_BUFFER_WIDTH_KEY to width,
          PIXEL_BUFFER_HEIGHT_KEY to height,
        ),
    )
  writer.addInput(input)
  check(writer.startWriting()) { "the writer refused to start: ${writer.error?.localizedDescription}" }
  writer.startSessionAtSourceTime(kCMTimeZero.readValue())
  repeat(frames) { index ->
    while (!input.readyForMoreMediaData) NSThread.sleepForTimeInterval(READY_POLL_SECONDS)
    val buffer = framesBuffer(adaptor, width, height) { x, y -> colourAt(index, x, y) }
    check(adaptor.appendPixelBuffer(buffer, withPresentationTime = CMTimeMake(index.toLong(), frameRate))) {
      "frame $index was refused: ${writer.error?.localizedDescription}"
    }
    CVPixelBufferRelease(buffer)
  }
  input.markAsFinished()
  val done = dispatch_semaphore_create(0)
  writer.finishWritingWithCompletionHandler { dispatch_semaphore_signal(done) }
  dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
  check(writer.error == null) { "the clip did not finish: ${writer.error?.localizedDescription}" }
}

@OptIn(ExperimentalForeignApi::class)
private fun framesBuffer(
  adaptor: AVAssetWriterInputPixelBufferAdaptor,
  width: Int,
  height: Int,
  colourAt: (Int, Int) -> Triple<Int, Int, Int>,
): CVPixelBufferRef =
  memScoped {
    val out = alloc<CVPixelBufferRefVar>()
    val pool = adaptor.pixelBufferPool ?: error("the adaptor has no buffer pool")
    CVPixelBufferPoolCreatePixelBuffer(null, pool, out.ptr)
    val buffer = out.value ?: error("the pool gave no buffer")
    CVPixelBufferLockBaseAddress(buffer, 0u)
    val base = CVPixelBufferGetBaseAddress(buffer)?.reinterpret<UByteVar>() ?: error("no base address")
    val row = CVPixelBufferGetBytesPerRow(buffer).toInt()
    for (y in 0 until height) {
      for (x in 0 until width) {
        val (red, green, blue) = colourAt(x, y)
        val offset = y * row + x * BGRA_BYTES
        base[offset] = blue.toUByte()
        base[offset + 1] = green.toUByte()
        base[offset + 2] = red.toUByte()
        base[offset + 3] = UByte.MAX_VALUE
      }
    }
    CVPixelBufferUnlockBaseAddress(buffer, 0u)
    buffer
  }

internal val OUT_OF_GAMUT_BARS =
  listOf(
    Triple(60, 220, 60),
    Triple(70, 215, 70),
    Triple(80, 210, 75),
    Triple(85, 205, 85),
    Triple(230, 40, 60),
    Triple(220, 60, 70),
    Triple(215, 75, 80),
    Triple(40, 200, 200),
  )

private val BARS =
  listOf(
    Triple(200, 140, 110),
    Triple(120, 180, 130),
    Triple(120, 130, 190),
    Triple(170, 170, 170),
    Triple(190, 170, 110),
    Triple(120, 170, 170),
    Triple(170, 120, 160),
    Triple(90, 90, 90),
  )

private const val CLIP_WIDTH = 640
private const val PATTERN_BITRATE = 40_000_000
private const val CLIP_HEIGHT = 360
private const val CLIP_FRAME_RATE = 30
private const val BGRA_BYTES = 4

private const val COLR_PRIMARIES_OFFSET = 8
private const val READY_POLL_SECONDS = 0.005
