package dev.jordond.filmstrip.avfoundation.internal.still

import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_BUFFER_HEIGHT_KEY
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_BUFFER_WIDTH_KEY
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.media.FrameRate
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterInputPixelBufferAdaptor
import platform.AVFoundation.AVAssetWriterStatus
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.AVFoundation.AVFileTypeQuickTimeMovie
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoWidthKey
import platform.AVFoundation.mediaTimeScale
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetDataSize
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferPoolCreatePixelBuffer
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVReturnSuccess
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.memset
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal enum class SeedWrite {
  Written,
  Slow,
  Failed,
}

@OptIn(ExperimentalForeignApi::class)
internal fun writeSeedMovie(
  path: String,
  frameRate: FrameRate,
  finishBudget: Duration? = null,
): SeedWrite {
  val url = NSURL.fileURLWithPath(path)
  val writer =
    AVAssetWriter.assetWriterWithURL(url, fileType = AVFileTypeQuickTimeMovie, error = null)
      ?: return SeedWrite.Failed

  val input =
    AVAssetWriterInput(
      mediaType = AVMediaTypeVideo,
      outputSettings =
        mapOf(
          AVVideoCodecKey to AVVideoCodecTypeH264,
          AVVideoWidthKey to SEED_SIDE,
          AVVideoHeightKey to SEED_SIDE,
        ),
    )
  input.expectsMediaDataInRealTime = false
  input.mediaTimeScale = MEDIA_TIMESCALE
  val adaptor =
    AVAssetWriterInputPixelBufferAdaptor(
      assetWriterInput = input,
      sourcePixelBufferAttributes = stillSeedBufferAttributes(),
    )

  if (!writer.canAddInput(input)) return SeedWrite.Failed
  writer.addInput(input)
  if (!writer.startWriting()) return SeedWrite.Failed
  writer.startSessionAtSourceTime(Duration.ZERO.toCMTime())

  val frames = seedFrames(frameRate)
  val deadline = TimeSource.Monotonic.markNow() + STILL_SEED_WRITE_BUDGET
  repeat(frames) { index ->
    val append = adaptor.appendBlackFrame(writer, STILL_SEED_LENGTH * index / frames, deadline)
    if (append != FrameAppend.Appended) {
      writer.cancelWriting()
      return seedWriteFor(append)
    }
  }

  input.markAsFinished()
  writer.endSessionAtSourceTime(STILL_SEED_LENGTH.toCMTime())
  return writer.finishAndWait(path, finishBudget?.let { TimeSource.Monotonic.markNow() + it } ?: deadline)
}

internal fun stillSeedBufferAttributes(): Map<Any?, Any?> =
  mapOf(
    PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt(),
    PIXEL_BUFFER_WIDTH_KEY to SEED_SIDE,
    PIXEL_BUFFER_HEIGHT_KEY to SEED_SIDE,
  )

internal fun seedFrames(frameRate: FrameRate): Int =
  (STILL_SEED_LENGTH.inWholeMilliseconds * frameRate.numerator / (MILLIS_PER_SECOND * frameRate.denominator))
    .toInt()
    .coerceAtLeast(
      1,
    )

@OptIn(ExperimentalForeignApi::class)
private fun AVAssetWriterInputPixelBufferAdaptor.appendBlackFrame(
  writer: AVAssetWriter,
  presentationTime: Duration,
  deadline: TimeMark,
): FrameAppend {
  assetWriterInput.awaitReady(writer, deadline)?.let { return it }
  val appended =
    memScoped {
      val pool = pixelBufferPool ?: return@memScoped false
      val holder = alloc<CVPixelBufferRefVar>()
      if (CVPixelBufferPoolCreatePixelBuffer(null, pool, holder.ptr) != kCVReturnSuccess) return@memScoped false
      val buffer = holder.value ?: return@memScoped false

      try {
        buffer.blacken()
        appendPixelBuffer(buffer, withPresentationTime = presentationTime.toCMTime())
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }
  return if (appended) FrameAppend.Appended else FrameAppend.Refused
}

internal enum class FrameAppend {
  Appended,
  TimedOut,
  Refused,
}

internal fun seedWriteFor(append: FrameAppend): SeedWrite =
  when (append) {
    FrameAppend.Appended -> SeedWrite.Written
    FrameAppend.TimedOut -> SeedWrite.Slow
    FrameAppend.Refused -> SeedWrite.Failed
  }

internal fun waitsForSeedInput(
  status: AVAssetWriterStatus,
  ready: Boolean,
): Boolean = !ready && status == AVAssetWriterStatusWriting

private fun AVAssetWriterInput.awaitReady(
  writer: AVAssetWriter,
  deadline: TimeMark,
): FrameAppend? {
  while (true) {
    val ready = readyForMoreMediaData
    if (!waitsForSeedInput(writer.status, ready)) return if (ready) null else FrameAppend.Refused
    if (deadline.hasPassedNow()) return FrameAppend.TimedOut
    usleep(READY_POLL_MICROS)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.blacken() {
  if (CVPixelBufferLockBaseAddress(this, 0uL) != kCVReturnSuccess) return
  try {
    CVPixelBufferGetBaseAddress(this)?.let { memset(it, 0, CVPixelBufferGetDataSize(this)) }
  } finally {
    CVPixelBufferUnlockBaseAddress(this, 0uL)
  }
}

@OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)
private fun AVAssetWriter.finishAndWait(
  path: String,
  deadline: TimeMark,
): SeedWrite {
  val finished = dispatch_semaphore_create(0)
  val settled = AtomicBoolean(false)
  finishWritingWithCompletionHandler {
    if (!settled.compareAndSet(expectedValue = false, newValue = true)) {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
    dispatch_semaphore_signal(finished)
  }
  val left = (-deadline.elapsedNow()).coerceAtLeast(Duration.ZERO)
  val timedOut = dispatch_semaphore_wait(finished, dispatch_time(DISPATCH_TIME_NOW, left.inWholeNanoseconds)) != 0L
  val abandoned = timedOut && settled.compareAndSet(expectedValue = false, newValue = true)
  return seedFinishFor(abandoned, status)
}

internal fun seedFinishFor(
  abandoned: Boolean,
  status: AVAssetWriterStatus,
): SeedWrite =
  when {
    abandoned -> SeedWrite.Slow
    status == AVAssetWriterStatusCompleted -> SeedWrite.Written
    else -> SeedWrite.Failed
  }

private const val MILLIS_PER_SECOND = 1_000L

internal val STILL_SEED_WRITE_BUDGET: Duration = 60.seconds

private const val READY_POLL_MICROS = 1_000u

internal val STILL_SEED_LENGTH: Duration = 1.seconds

internal const val SEED_SIDE = 64
