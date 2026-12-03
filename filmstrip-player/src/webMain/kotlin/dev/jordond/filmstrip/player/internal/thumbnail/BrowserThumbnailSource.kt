package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import dev.jordond.filmstrip.webcodecs.webCodecsExportEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

internal class BrowserThumbnailSource(
  private val scope: CoroutineScope,
  private val planner: BrowserThumbnailPlanner,
) : ThumbnailSource {
  var openPreviews: Int = 0
    private set

  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable {
    var delivered = false

    val job =
      scope.launch {
        val outcome = render(request)
        if (!delivered) {
          delivered = true
          callback.onThumbnail(outcome)
        }
      }

    return Cancellable {
      delivered = true
      job.cancel()
    }
  }

  private suspend fun render(request: ThumbnailRequest): FrameResult {
    val resolved =
      when (val plan = lowerThumbnail { planner.lower(request) }) {
        is PlanResult.Refused -> return FrameResult.Failure(plan.error)
        is PlanResult.Ready -> plan.plan.resolved
      }

    val preview = resolved.toBrowserPreview(request.composition)
    openPreviews++
    try {
      val frame =
        preview.frameAt(request.position)
          ?: return FrameResult.Failure(
            FilmstripError.SourceUnreadable(request.composition.toString(), noFrame(request)),
          )

      return FrameResult.Success(
        image = PlatformImage(frame.size.width, frame.size.height, frame.pixels),
        presentationTime = frame.presentationTime,
      )
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Throwable,
    ) {
      return FrameResult.Failure(
        FilmstripError.Underlying(null, broken.failureDetail()),
      )
    } finally {
      preview.release()
      openPreviews--
    }
  }

  private companion object {
    fun noFrame(request: ThumbnailRequest): String = "The composition has no frame at ${request.position}."
  }
}
