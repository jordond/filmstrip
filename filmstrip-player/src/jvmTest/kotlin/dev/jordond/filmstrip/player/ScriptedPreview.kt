package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewAudioStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.PreviewPlan
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration

internal class ScriptedPlanner(
  components: FilmstripComponents = CONTRACT_COMPONENTS,
  private val previewAudio: Boolean = true,
  private val holdKeyReads: Boolean = false,
  private val script: (at: Duration) -> ScriptedStream,
) : FfmpegPreviewPlanner(components) {
  @Volatile
  var opened: List<ScriptedStream> = emptyList()
    private set

  override suspend fun open(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult = PreviewStreamResult.Opened(script(at).also { opened = opened + it })

  @Volatile
  var audibleOpens: Int = 0
    private set

  override suspend fun openWithAudio(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult {
    audibleOpens++
    return open(plan, composition, at)
  }

  override suspend fun hasPreviewAudio(): Boolean = previewAudio

  val keyReads = CopyOnWriteArrayList<KeyAsk>()

  @Volatile
  var cancelledKeyReads: Int = 0
    private set

  override suspend fun readKeys(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? {
    keyReads += ask
    if (!holdKeyReads) return null
    try {
      awaitCancellation()
    } catch (cancelled: CancellationException) {
      cancelledKeyReads++
      throw cancelled
    }
  }
}

internal class ScriptedStream(
  override val startPosition: Duration,
  private val frames: Long,
  private val status: Int,
  private val stderr: String = "",
  private val readGate: StreamGate? = null,
  private val exitGate: StreamGate? = null,
  private val failure: FilmstripError? = null,
  override val audio: PreviewAudioStream? = null,
) : PreviewStream {
  private var sent = 0L

  @Volatile
  var closed: Boolean = false
    private set

  override val size: Size = Size(1, 1)

  override suspend fun next(): ByteArray? {
    if (sent == frames) readGate?.pass()
    if (closed || sent == frames) return null
    sent++
    return ByteArray(BYTES_PER_PIXEL)
  }

  override suspend fun exitStatus(): Int {
    if (!closed) exitGate?.pass()
    return if (closed) KILLED else status
  }

  override fun errors(): String = stderr

  override fun exitError(status: Int): FilmstripError = failure ?: FilmstripError.Underlying(status, stderr)

  override fun close() {
    closed = true
  }

  private companion object {
    const val BYTES_PER_PIXEL = 4

    const val KILLED = 143
  }
}

internal class StreamGate {
  private val reached = CompletableDeferred<Unit>()
  private val opened = CompletableDeferred<Unit>()

  val isReached: Boolean get() = reached.isCompleted

  @Volatile
  var isPassed: Boolean = false
    private set

  fun open() {
    opened.complete(Unit)
  }

  suspend fun pass() {
    reached.complete(Unit)
    withContext(NonCancellable) { opened.await() }
    isPassed = true
  }
}
