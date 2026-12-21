package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.previewFrameReadback
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(InternalFilmstripApi::class)
internal class ReportingEngine(
  private val outputSize: Size,
  private val monitors: Boolean = false,
) : PlayerEngine {
  override val id: PlayerEngineId = PlayerEngineId("reporting")

  override val features: PlayerFeatures =
    PlayerFeatures(if (monitors) setOf(PlayerFeature.AudioMonitoring) else emptySet())

  val volumes: MutableList<Float> = mutableListOf()

  override val readback: PreviewFrameReadback = previewFrameReadback { _, _ -> Cancellable { } }

  override val commandDispatcher: CoroutineDispatcher = Dispatchers.Unconfined

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    callback.onResult(SetCompositionResult.Success(5.seconds))
    return Cancellable { }
  }

  override fun addListener(listener: EngineListener): Cancellable {
    listener.onPreviewInfo(
      PreviewInfo(outputSize, 1f, EffectParity.Exact, emptyList(), emptyList(), inertNotices = emptyList()),
    )
    return Cancellable { }
  }

  override fun setExportSpec(spec: ExportSpec): Unit = Unit

  override fun dispose(): Unit = Unit

  override fun play(): Unit = Unit

  override fun pause(): Unit = Unit

  override fun seekTo(
    position: Duration,
    accuracy: SeekAccuracy,
  ): Unit = Unit

  override fun stepFrames(frames: Int): Unit = Unit

  override fun beginScrub(): Unit = Unit

  override fun endScrub(): Unit = Unit

  override fun beginShuttle(rate: Float): Unit = Unit

  override fun endShuttle(): Unit = Unit

  override fun setVolume(volume: Float) {
    volumes += volume
  }

  override fun setLoopRange(range: TimeRange?): Unit = Unit

  override fun setPlaybackRange(range: TimeRange?): Unit = Unit

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit
}
