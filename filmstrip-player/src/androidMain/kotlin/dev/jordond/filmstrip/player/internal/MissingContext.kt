package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.previewFrameReadback
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

internal class MissingContextPlayerEngine(
  parent: CoroutineScope,
) : BasePlayerEngine(parent) {
  private val error =
    PlaybackError.ContextMissing(FilmstripContext.MISSING_CONTEXT)

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.media3")

  override val features: PlayerFeatures = PlayerFeatures(emptySet())

  override val readback: PreviewFrameReadback =
    previewFrameReadback { _, callback ->
      callback.onReadback(ReadbackResult.Failure(error))
      Cancellable { }
    }

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    if (isReleased) {
      callback.onResult(SetCompositionResult.Superseded)
      return Cancellable { }
    }
    setStatus(PlaybackStatus.Error(error))
    emitEvent(PlaybackEvent.Failed(error))
    callback.onResult(SetCompositionResult.Failure(error))
    return Cancellable { }
  }

  override fun readPosition(): Duration = Duration.ZERO

  override fun isSeekReady(): Boolean = false

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ): Unit = Unit

  override fun onPlay(): Unit = Unit

  override fun onPause(): Unit = Unit

  override fun onRelease(): Unit = Unit

  override fun onStepFrames(frames: Int): Unit = Unit

  override fun setVolume(volume: Float): Unit = Unit

  override fun setLoopRange(range: TimeRange?): Unit = Unit

  override fun setPlaybackRange(range: TimeRange?): Unit = Unit

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit

  override fun setExportSpec(spec: ExportSpec): Unit = Unit
}

internal object MissingContextThumbnailSource : ThumbnailSource {
  private val failure =
    FrameResult.Failure(
      FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT),
    )

  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable {
    callback.onThumbnail(failure)
    return Cancellable { }
  }
}
