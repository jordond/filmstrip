@file:OptIn(ExperimentalForeignApi::class)

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackCallback
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetImageGeneratorCompletionHandler
import platform.AVFoundation.AVAssetImageGeneratorResult
import platform.AVFoundation.AVAssetImageGeneratorSucceeded
import platform.AVFoundation.valueWithCMTime
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetColorSpace
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTime
import platform.Foundation.NSError
import platform.Foundation.NSValue
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class)
internal class AvFrameReadback(
  private val scope: CoroutineScope,
  private val composition: () -> AvComposition?,
  private val policy: () -> PreviewQualityPolicy,
  private val renderScale: () -> Float,
  private val frameRate: () -> FrameRate?,
  private val deadline: Duration = AV_READBACK_DEADLINE,
  private val generate: FrameGeneration = ::generateFrame,
) : PreviewFrameReadback {
  override fun requestFrame(
    position: Duration,
    callback: ReadbackCallback,
  ): Cancellable {
    val av = composition() ?: return refuse(callback, NO_COMPOSITION)
    val scale = renderScale()
    val asked = frameRate()?.let { rate -> outputSlotTime(outputSlotOf(position, rate), rate) } ?: position
    var delivered = false
    var current = 0
    var generator: AVAssetImageGenerator? = null
    var watchdog: Job? = null

    fun deliver(
      attempt: Int,
      outcome: ReadbackResult,
    ) {
      scope.launch {
        if (!delivered && attempt == current) {
          delivered = true
          watchdog?.cancel()
          callback.onReadback(outcome)
        }
      }
    }

    fun ask() {
      val attempt = ++current
      val fresh = generatorFor(av)
      generator = fresh
      generate(fresh, asked) { _, image, actualTime, result, error ->
        val outcome =
          try {
            readback(image, actualTime, result, error, av, scale)
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Exception,
          ) {
            ReadbackResult.Failure(
              PlaybackError.Underlying(
                null,
                broken.failureDetail(),
              ),
            )
          }
        deliver(attempt, outcome)
      }
    }

    ask()
    watchdog =
      scope.launch {
        delay(deadline)
        if (delivered) return@launch
        generator?.cancelAllCGImageGeneration()
        ask()
        delay(deadline)
        if (delivered) return@launch
        generator?.cancelAllCGImageGeneration()
        val stalled =
          ReadbackResult.Failure(
            PlaybackError.Underlying(
              null,
              stalledReadbackMessage(position, deadline),
            ),
          )
        deliver(current, stalled)
      }

    return Cancellable {
      delivered = true
      watchdog?.cancel()
      generator?.cancelAllCGImageGeneration()
    }
  }

  private fun generatorFor(av: AvComposition): AVAssetImageGenerator =
    AVAssetImageGenerator(asset = av.composition).apply {
      videoComposition = av.videoComposition
      requestedTimeToleranceBefore = Duration.ZERO.toCMTime()
      requestedTimeToleranceAfter = Duration.ZERO.toCMTime()
      cappedSize(av)?.let { maximumSize = it }
    }

  private fun cappedSize(av: AvComposition): CValue<CGSize>? {
    val size = av.renderSize ?: return null
    val cap = policy().cappedHeight(size.height) ?: return null
    return CGSizeMake(size.width.toDouble() * cap / size.height, cap.toDouble())
  }

  private fun readback(
    image: CGImageRef?,
    actualTime: CValue<CMTime>,
    result: AVAssetImageGeneratorResult,
    error: NSError?,
    av: AvComposition,
    scale: Float,
  ): ReadbackResult {
    if (result != AVAssetImageGeneratorSucceeded || image == null) {
      val reason = error?.localizedDescription ?: "the generator returned no frame"
      return ReadbackResult.Failure(
        PlaybackError.Underlying(error?.code?.toInt(), reason),
      )
    }

    val width = CGImageGetWidth(image).toInt()
    val height = CGImageGetHeight(image).toInt()
    return ReadbackResult.Success(
      ReadbackFrame(
        pixels = image.toRgba(width, height),
        size = Size(width, height),
        presentationTime = actualTime.toDuration(),
        colorSpace = if (av.encodesHdr) ColorSpace.Bt2020 else ColorSpace.Bt709,
        renderScale = scale,
      ),
    )
  }

  private fun CGImageRef.toRgba(
    width: Int,
    height: Int,
  ): ByteArray {
    val pixels = ByteArray(width * height * CHANNELS)
    val own = CGImageGetColorSpace(this)
    val fallback = if (own == null) CGColorSpaceCreateDeviceRGB() else null

    try {
      pixels.usePinned { pinned ->
        val context =
          CGBitmapContextCreate(
            data = pinned.addressOf(0),
            width = width.toULong(),
            height = height.toULong(),
            bitsPerComponent = BITS_PER_CHANNEL.toULong(),
            bytesPerRow = (width * CHANNELS).toULong(),
            space = own ?: fallback,
            bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
          ) ?: error("Core Graphics refused a bitmap context for a ${width}x$height frame.")
        try {
          CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), this)
        } finally {
          CGContextRelease(context)
        }
      }
    } finally {
      fallback?.let(::CGColorSpaceRelease)
    }

    return pixels
  }

  private fun refuse(
    callback: ReadbackCallback,
    message: String,
  ): Cancellable {
    callback.onReadback(ReadbackResult.Failure(PlaybackError.SourceUnreadable(message)))
    return Cancellable { }
  }

  private companion object {
    const val CHANNELS = 4
    const val BITS_PER_CHANNEL = 8
    const val NO_COMPOSITION = "No composition is loaded, so there is no frame to read back."
  }
}

internal typealias FrameGeneration = (AVAssetImageGenerator, Duration, AVAssetImageGeneratorCompletionHandler) -> Unit

internal fun generateFrame(
  generator: AVAssetImageGenerator,
  time: Duration,
  handler: AVAssetImageGeneratorCompletionHandler,
) {
  generator.generateCGImagesAsynchronouslyForTimes(listOf(NSValue.valueWithCMTime(time.toCMTime())), handler)
}
