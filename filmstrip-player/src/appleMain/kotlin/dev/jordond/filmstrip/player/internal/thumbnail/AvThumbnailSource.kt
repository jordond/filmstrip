package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetImageGeneratorResult
import platform.AVFoundation.AVAssetImageGeneratorSucceeded
import platform.AVFoundation.valueWithCMTime
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRetain
import platform.CoreMedia.CMTime
import platform.Foundation.NSError
import platform.Foundation.NSValue
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal class AvThumbnailSource(
  private val scope: CoroutineScope,
  private val planner: AvThumbnailPlanner,
) : ThumbnailSource {
  private val generating = MutableStateFlow(0)

  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable {
    val delivery = ThumbnailDelivery(callback)

    val job =
      scope.launch {
        when (val plan = lowerThumbnail { planner.lower(request) }) {
          is PlanResult.Refused -> delivery.deliver(FrameResult.Failure(plan.error))
          is PlanResult.Ready -> generate(plan.plan, request.position, request.precise, delivery)
        }
      }

    return Cancellable {
      delivery.cancel()
      job.cancel()
    }
  }

  suspend fun awaitRequestsSettled() {
    scope.coroutineContext.job.children
      .forEach { it.join() }
    generating.first { it == 0 }
  }

  private fun generate(
    av: AvComposition,
    position: Duration,
    precise: Boolean,
    delivery: ThumbnailDelivery,
  ) {
    val generator =
      AVAssetImageGenerator(asset = av.composition).apply {
        videoComposition = av.videoComposition
        if (precise) {
          requestedTimeToleranceBefore = Duration.ZERO.toCMTime()
          requestedTimeToleranceAfter = Duration.ZERO.toCMTime()
        }
      }
    if (!delivery.attach(generator)) {
      av.discard()
      return
    }

    generating.update { it + 1 }
    generator.generateCGImagesAsynchronouslyForTimes(
      listOf(NSValue.valueWithCMTime(position.toCMTime())),
    ) { _, image, actualTime, result, error ->
      val outcome =
        try {
          toResult(av, image, actualTime, result, error)
        } catch (
          @Suppress("TooGenericExceptionCaught") broken: Exception,
        ) {
          FrameResult.Failure(
            FilmstripError.Underlying(
              null,
              broken.failureDetail(),
            ),
          )
        }
      try {
        delivery.deliver(outcome)
      } finally {
        generating.update { it - 1 }
        av.discard()
      }
    }
  }

  private fun toResult(
    av: AvComposition,
    image: CGImageRef?,
    actualTime: CValue<CMTime>,
    result: AVAssetImageGeneratorResult,
    error: NSError?,
  ): FrameResult {
    if (result != AVAssetImageGeneratorSucceeded || image == null) {
      return FrameResult.Failure(
        FilmstripError.Underlying(
          platformCode = error?.code?.toInt(),
          message = error?.localizedDescription ?: NO_FRAME,
        ),
      )
    }
    av.chainFailure()?.let { return FrameResult.Failure(it) }

    return FrameResult.Success(
      image = PlatformImage(CGImageRetain(image)),
      presentationTime = actualTime.toDuration(),
    )
  }

  private companion object {
    const val NO_FRAME = "The image generator returned no frame."
  }
}

@OptIn(ExperimentalForeignApi::class)
private class ThumbnailDelivery(
  private val callback: ThumbnailCallback,
) {
  private val settled = AtomicInt(OPEN)
  private val generator = AtomicReference<AVAssetImageGenerator?>(null)

  fun deliver(result: FrameResult) {
    if (!settled.compareAndSet(OPEN, SETTLED)) return
    generator.value = null
    callback.onThumbnail(result)
  }

  fun attach(running: AVAssetImageGenerator): Boolean {
    if (settled.value != OPEN) return false
    generator.value = running
    if (settled.value != OPEN) {
      running.cancelAllCGImageGeneration()
      return false
    }
    return true
  }

  fun cancel() {
    settled.value = SETTLED
    generator.value?.cancelAllCGImageGeneration()
    generator.value = null
  }

  private companion object {
    const val OPEN = 0
    const val SETTLED = 1
  }
}
