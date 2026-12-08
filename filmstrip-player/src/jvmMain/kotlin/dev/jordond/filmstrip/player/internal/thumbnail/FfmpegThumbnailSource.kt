package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.failedExit
import dev.jordond.filmstrip.player.internal.frameAt
import dev.jordond.filmstrip.player.internal.frameRate
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

internal class FfmpegThumbnailSource(
  private val scope: CoroutineScope,
  private val planner: FfmpegThumbnailPlanner,
) : ThumbnailSource {
  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable {
    val delivered = AtomicBoolean(false)

    val job =
      scope.launch {
        val outcome = render(request)
        if (delivered.compareAndSet(false, true)) {
          callback.onThumbnail(outcome)
        } else {
          (outcome as? FrameResult.Success)?.image?.close()
        }
      }

    return Cancellable {
      delivered.set(true)
      job.cancel()
    }
  }

  private suspend fun render(request: ThumbnailRequest): FrameResult {
    val plan =
      when (val result = lowerThumbnail { planner.lower(request) }) {
        is PlanResult.Refused -> return FrameResult.Failure(result.error)
        is PlanResult.Ready -> result.plan
      }

    val stream =
      when (val opened = planner.open(plan, request.composition, request.position)) {
        is PreviewStreamResult.Refused -> return FrameResult.Failure(opened.error)
        is PreviewStreamResult.Opened -> opened.stream
      }

    try {
      val frame =
        stream.frameAt(request.position, plan.resolved.frameRate)
          ?: return FrameResult.Failure(
            stream.failedExit()
              ?: FilmstripError.Underlying(null, noFrame(request.position)),
          )

      return FrameResult.Success(
        image = PlatformImage(frame.pixels.toBufferedImage(plan.resolved.output.size), planner.stillEncoder),
        presentationTime = frame.position,
      )
    } finally {
      stream.close()
    }
  }

  private companion object {
    fun noFrame(at: Duration): String = "The preview ran out of frames before $at."
  }
}

private fun ByteArray.toBufferedImage(size: Size): BufferedImage {
  val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
  val argb = IntArray(size.width * size.height)

  for (pixel in argb.indices) {
    val base = pixel * CHANNELS
    argb[pixel] =
      OPAQUE_ALPHA or
      ((this[base].toInt() and BYTE_MASK) shl RED_SHIFT) or
      ((this[base + 1].toInt() and BYTE_MASK) shl GREEN_SHIFT) or
      (this[base + 2].toInt() and BYTE_MASK)
  }

  image.setRGB(0, 0, size.width, size.height, argb, 0, size.width)
  return image
}

private const val CHANNELS = 4
private const val BYTE_MASK = 0xFF
private const val OPAQUE_ALPHA = 0xFF shl 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
