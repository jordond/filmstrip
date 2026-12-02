package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.effectsRevision
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.time.Duration

internal class ThumbnailDispatcher(
  private val components: ComponentRegistry,
) {
  fun frames(
    composition: Composition,
    at: List<Duration>,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): Flow<FrameResult> =
    flow {
      if (at.isEmpty()) return@flow

      val effectsRevision = composition.effectsRevision()
      val requests =
        at.map {
          ThumbnailRequest(
            composition,
            it,
            heightPx,
            effectsRevision,
            precise = false,
            exportSpec,
          )
        }
      val source =
        components.thumbnailSourceFactories.firstNotNullOfOrNull { it.create(requests.first(), components) }
      if (source == null) {
        val failure = FrameResult.Failure(missing())
        repeat(requests.size) { emit(failure) }
        return@flow
      }

      val arrivals = Channel<FrameResult>(Channel.UNLIMITED, onUndeliveredElement = { it.dispose() })
      val handle =
        try {
          source.requestThumbnails(requests) { _, result ->
            if (arrivals.trySend(result).isFailure) result.dispose()
          }
        } catch (
          @Suppress("TooGenericExceptionCaught") broken: Throwable,
        ) {
          arrivals.cancel()
          throw broken
        }

      try {
        repeat(requests.size) {
          val result = arrivals.receive()
          try {
            emit(result)
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Throwable,
          ) {
            if (!currentCoroutineContext().isActive) (result as? FrameResult.Success)?.image?.close()
            throw broken
          }
        }
      } finally {
        handle.cancel()
        arrivals.cancel()
      }
    }

  suspend fun frame(request: ThumbnailRequest): FrameResult {
    val source =
      components.thumbnailSourceFactories.firstNotNullOfOrNull { it.create(request, components) }
        ?: return FrameResult.Failure(missing())

    return suspendCancellableCoroutine { continuation ->
      var issued: Cancellable? = null
      var delivered = false

      val handle =
        source.requestThumbnail(
          request,
        ) { result ->
          delivered = true
          issued?.cancel()
          continuation.resume(result) { _, dropped, _ ->
            (dropped as? FrameResult.Success)?.image?.close()
          }
        }
      issued = handle

      if (delivered) handle.cancel()
      continuation.invokeOnCancellation { handle.cancel() }
    }
  }

  private fun FrameResult.dispose() {
    (this as? FrameResult.Success)?.image?.close()
  }

  private fun missing(): FilmstripError.BackendMissing =
    FilmstripError.BackendMissing(
      artifact = "dev.jordond.filmstrip:filmstrip-player",
      message =
        "No thumbnail source claimed the request. Effect-applied frames need " +
          "dev.jordond.filmstrip:filmstrip-player, registered with " +
          "Filmstrip { playerBackend() }. " +
          "${components.thumbnailSourceFactories.size} factories were consulted.",
    )
}
