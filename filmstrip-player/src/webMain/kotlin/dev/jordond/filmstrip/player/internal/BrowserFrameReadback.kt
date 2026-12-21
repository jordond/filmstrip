package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.ReadbackCallback
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class)
internal class BrowserFrameReadback(
  private val scope: CoroutineScope,
  private val preview: () -> BrowserPreview?,
  private val renderScale: () -> Float,
  private val held: (position: Duration) -> PreviewFrame? = { null },
) : PreviewFrameReadback,
  HdrPreviewReadback {
  override fun requestFrame(
    position: Duration,
    callback: ReadbackCallback,
  ): Cancellable {
    val target = preview() ?: return refuse(callback, NO_COMPOSITION)
    val scale = renderScale()
    var delivered = false

    val job =
      scope.launch {
        val outcome =
          try {
            when (val frame = held(position) ?: target.frameAt(position)) {
              null -> {
                ReadbackResult.Failure(PlaybackError.Underlying(null, NO_READBACK_FRAME))
              }
              else -> {
                ReadbackResult.Success(
                  ReadbackFrame(
                    pixels = frame.pixels,
                    size = frame.size,
                    presentationTime = frame.presentationTime,
                    colorSpace = ColorSpace.Bt709,
                    renderScale = scale,
                  ),
                )
              }
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Throwable,
          ) {
            ReadbackResult.Failure(
              PlaybackError.Underlying(
                null,
                broken.failureDetail(),
              ),
            )
          }

        if (!delivered) {
          delivered = true
          callback.onReadback(outcome)
        }
      }

    return Cancellable {
      delivered = true
      job.cancel()
    }
  }

  override suspend fun hdrFrameAt(position: Duration): HdrPreviewResult = scope.async { readCodes(position) }.await()

  private suspend fun readCodes(position: Duration): HdrPreviewResult {
    val target = preview() ?: return HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(NO_COMPOSITION))
    if (target.hdrTransfer == null) return HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(NO_HDR_GRADE))
    return try {
      val read =
        target.codesAt(position)
          ?: return HdrPreviewResult.Failure(PlaybackError.Underlying(null, NO_READBACK_FRAME))
      HdrPreviewResult.Success(HdrPreviewFrame(read.codes, read.size, read.presentationTime, read.transfer))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Throwable,
    ) {
      HdrPreviewResult.Failure(
        PlaybackError.Underlying(null, broken.failureDetail()),
      )
    }
  }

  private fun refuse(
    callback: ReadbackCallback,
    message: String,
  ): Cancellable {
    callback.onReadback(ReadbackResult.Failure(PlaybackError.SourceUnreadable(message)))
    return Cancellable { }
  }

  private companion object {
    const val NO_COMPOSITION = "No composition is loaded, so there is no frame to read back."
    const val NO_HDR_GRADE = "The composition is on an SDR grade, so there are no HDR codes to read."
  }
}

internal const val NO_READBACK_FRAME = "The composition has no frame at that position."
