package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.previewFrameReadback
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration

internal class FakePlayerEngine(
  override val commandDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
  private val onCall: () -> Unit = { },
) : PlayerEngine {
  val listeners: MutableList<EngineListener> = mutableListOf()
  val requests: MutableList<SetCompositionRequest> = mutableListOf()
  val seeks: MutableList<Pair<Duration, SeekAccuracy>> = mutableListOf()
  val calls: MutableList<String> = mutableListOf()
  var cancelledRequests: Int = 0
    private set
  var disposed: Boolean = false
    private set

  private val callbacks: MutableList<SetCompositionCallback> = mutableListOf()

  override val id: PlayerEngineId = PlayerEngineId("fake")

  override val features: PlayerFeatures = PlayerFeatures(emptySet())

  var readbacks: Int = 0

  override val readback: PreviewFrameReadback =
    previewFrameReadback { _, _ ->
      readbacks++
      Cancellable { }
    }

  fun push(event: EngineListener.() -> Unit) {
    listeners.toList().forEach(event)
  }

  fun answerLast(result: SetCompositionResult) {
    callbacks.last().onResult(result)
  }

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    onCall()
    requests += request
    callbacks += callback
    return Cancellable { cancelledRequests++ }
  }

  override fun addListener(listener: EngineListener): Cancellable {
    onCall()
    listeners += listener
    return Cancellable { listeners -= listener }
  }

  override fun play() {
    onCall()
    calls += "play"
  }

  override fun pause() {
    onCall()
    calls += "pause"
  }

  override fun seekTo(
    position: Duration,
    accuracy: SeekAccuracy,
  ) {
    onCall()
    seeks += position to accuracy
  }

  override fun stepFrames(frames: Int) {
    onCall()
    calls += "step $frames"
  }

  override fun beginScrub() {
    onCall()
    calls += "begin scrub"
  }

  override fun endScrub() {
    onCall()
    calls += "end scrub"
  }

  override fun beginShuttle(rate: Float) {
    onCall()
    calls += "shuttle $rate"
  }

  override fun endShuttle() {
    onCall()
    calls += "endShuttle"
  }

  override fun setVolume(volume: Float) {
    onCall()
    calls += "volume $volume"
  }

  override fun setLoopRange(range: TimeRange?) {
    onCall()
    calls += "loop $range"
  }

  override fun setPlaybackRange(range: TimeRange?) {
    onCall()
    calls += "range $range"
  }

  override fun setQualityPolicy(policy: PreviewQualityPolicy) {
    onCall()
    calls += "quality $policy"
  }

  override fun setExportSpec(spec: ExportSpec) {
    onCall()
    calls += "export ${spec.hdr}"
  }

  override fun dispose() {
    onCall()
    disposed = true
  }
}
