package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserAudioPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class BrowserTransport(
  private val scope: CoroutineScope,
  private val guard: WrapGuard,
  private val startAudio: suspend (graph: BrowserAudioPreview?, from: Duration) -> Unit,
  private val preview: () -> BrowserPreview?,
  private val audio: () -> BrowserAudioPreview?,
  private val clock: () -> PreviewClock,
  private val resolved: () -> ResolvedComposition?,
  private val position: () -> Duration,
  private val loopRange: () -> TimeRange?,
  private val playbackRange: () -> TimeRange?,
  private val wrapTo: (Duration) -> Unit,
  private val setStatus: (PlaybackStatus) -> Unit,
  private val setPlayWhenReady: (Boolean) -> Unit,
  private val reportExternalPlayWhenReady: (Boolean) -> Unit,
  private val emitEvent: (PlaybackEvent) -> Unit,
  private val fail: (broken: Throwable, fallback: String) -> Unit,
) {
  private val fenced = mutableListOf<Job>()
  private var starting: Job? = null
  private var reachedEnd = false
  private var startedAt: Duration? = null

  var wantsPlayback = false
    private set

  val started: Boolean get() = startedAt != null

  val startPending: Boolean get() = starting?.isActive == true

  private val loops =
    BrowserPlaybackLoops(
      scope = scope,
      isPlaying = { wantsPlayback },
      onTick = ::onTick,
      onFrame = {
        val target = preview()
        target?.fillAhead(position())
        target != null
      },
    )

  fun play() {
    leaveEnd()
    wantsPlayback = true
    if (preview() != null) launchStart { position() }
  }

  fun pause() {
    wantsPlayback = false
    stop()
  }

  fun clearEnd() {
    reachedEnd = false
  }

  fun leaveEnd() {
    if (!reachedEnd) return
    reachedEnd = false
    setStatus(PlaybackStatus.Ready)
  }

  fun stopForPlatform() {
    if (!wantsPlayback) return
    wantsPlayback = false
    stop()
    reportExternalPlayWhenReady(false)
  }

  fun onAudioStateChanged() {
    if (wantsPlayback && audio()?.isRunning == false) stopForPlatform()
  }

  fun fence(job: Job) {
    fenced.removeAll { it.isCompleted }
    fenced += job
  }

  suspend fun awaitQuiet() {
    while (true) {
      fenced.removeAll { it.isCompleted }
      val next = fenced.firstOrNull() ?: return
      next.join()
    }
  }

  fun launchStart(from: () -> Duration) {
    starting?.cancel()
    val job = scope.launch { start(from()) }
    starting = job
    fence(job)
  }

  fun stop() {
    cancelStart()
    clock().stop()
    audio()?.stop()
    startedAt = null
    loops.stop()
    preview()?.flush()
  }

  private fun cancelStart() {
    starting?.cancel()
    starting = null
  }

  private suspend fun start(from: Duration) {
    loops.stop()
    if (!sounded { startAudio(audio(), from) }) return
    clock().start(from)
    startedAt = wallClock()
    loops.start()
  }

  private suspend fun onTick() {
    if (!wantsPlayback) return
    val composition = resolved() ?: return
    val duration = composition.duration
    val at = position()

    if (refusedToStart()) {
      stopForPlatform()
      return
    }

    if (!sounded { audio()?.pump(at) }) return

    val range = loopRange()
    val rate = composition.frameRate
    val wrap = range?.let { loopWrapOf(it, duration, rate) }
    if (range != null && wrap != null && at >= wrap.at) {
      if (guard.mayWrap(running = wantsPlayback)) {
        wrapTo(outputSlotTime(wrap.firstSlot, rate))
        emitEvent(PlaybackEvent.RangeLooped(range))
      }
      return
    }

    val end = playbackRange()?.endExclusive ?: duration
    if (at >= end && !reachedEnd) {
      reachedEnd = true
      wantsPlayback = false
      stop()
      setStatus(PlaybackStatus.Ended)
      setPlayWhenReady(false)
      emitEvent(PlaybackEvent.Ended(at, duration))
    }
  }

  private suspend fun sounded(work: suspend () -> Unit): Boolean =
    try {
      work()
      true
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Throwable,
    ) {
      wantsPlayback = false
      stop()
      setPlayWhenReady(false)
      fail(broken, AUDIO_BROKE)
      false
    }

  private fun refusedToStart(): Boolean {
    val graph = audio() ?: return false
    if (graph.isRunning) return false
    val since = startedAt ?: return false
    return wallClock() - since >= AUTOPLAY_GRACE
  }

  private fun wallClock(): Duration = performance.now().milliseconds
}

internal val AUTOPLAY_GRACE: Duration = 250.milliseconds

private const val AUDIO_BROKE = "The browser could not play this composition's audio."
