package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.isJsForeignFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

internal class BrowserSeeks(
  private val scope: CoroutineScope,
  private val guard: WrapGuard,
  private val transport: BrowserTransport,
  private val preview: () -> BrowserPreview?,
  private val resolved: () -> ResolvedComposition?,
  private val clock: () -> PreviewClock,
  private val loopRange: () -> TimeRange?,
  private val isWrapSeek: () -> Boolean,
  private val readNeighbours: suspend (preview: BrowserPreview, source: MediaSource, ask: KeyAsk) -> SyncNeighbours?,
  private val keyReadDeadline: Duration,
  private val onBroken: (Throwable) -> Unit,
) {
  private var serial = 0

  fun seek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val target = preview()
    val composition = resolved()
    if (target == null || composition == null) {
      onComplete(position)
      return
    }

    guard.seekIssued(wrap = isWrapSeek())
    val seek = ++serial
    transport.fence(
      scope.launch {
        val requested = position.coerceAtLeast(Duration.ZERO).coerceAtMost(composition.duration)
        val sent =
          when (accuracy) {
            SeekAccuracy.Exact -> {
              composition.seekLandingOf(requested)
            }
            SeekAccuracy.Nearest -> {
              composition
                .nearestSeekLanding(
                  requested,
                  keyReadDeadline,
                ) { source, ask -> readNeighbours(target, source, ask) }
                .time
            }
          }
        if (seek != serial) {
          onComplete(clock().position.coerceIn(Duration.ZERO, composition.duration))
          return@launch
        }
        val redirect =
          guard.seekLanded(
            loopRange()?.let { loopWrapOf(it, composition.duration, composition.frameRate) },
          )
        if (redirect != null) guard.seekLanded(null)
        val landing = redirect?.let { outputSlotTime(it, composition.frameRate) } ?: sent

        transport.leaveEnd()
        target.flush()
        clock().moveTo(landing)
        if (transport.wantsPlayback) transport.launchStart { landing }
        onComplete(landing)
      },
    )
  }

  fun present(
    position: Duration,
    draw: suspend (preview: BrowserPreview, at: Duration) -> PreviewFrame?,
    onComplete: (landed: Duration, frame: PreviewFrame?) -> Unit,
  ) {
    val target = preview()
    val composition = resolved()
    if (target == null || composition == null) {
      onComplete(position, null)
      return
    }

    guard.seekIssued()
    val seek = ++serial
    transport.fence(
      scope.launch {
        val landing = composition.seekLandingOf(position.coerceIn(Duration.ZERO, composition.duration))
        val frame =
          try {
            draw(target, landing)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Throwable,
          ) {
            if (!broken.isJsForeignFailure()) onBroken(broken)
            null
          }
        if (seek != serial) {
          onComplete(clock().position.coerceIn(Duration.ZERO, composition.duration), null)
          return@launch
        }
        guard.seekLanded(null)
        transport.leaveEnd()
        clock().moveTo(landing)
        if (transport.wantsPlayback) transport.launchStart { landing }
        onComplete(landing, frame)
      },
    )
  }

  fun invalidate() {
    serial++
  }
}
