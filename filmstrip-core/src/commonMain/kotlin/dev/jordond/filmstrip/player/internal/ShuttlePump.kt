package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.ShuttleEdge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class ShuttlePump(
  private val scope: CoroutineScope,
  private val pollInterval: Duration,
  private val timeSource: TimeSource,
  private val bounds: () -> ClosedRange<Duration>?,
  private val landingOf: (Duration) -> Duration,
  private val canPresent: () -> Boolean,
  private val present: (position: Duration, onPresented: (landed: Duration) -> Unit) -> Unit,
  private val onFrame: (landed: Duration) -> Unit,
  private val onEdge: (edge: ShuttleEdge, position: Duration) -> Unit,
  private val onLateFrame: (landed: Duration) -> Unit,
) {
  private class Run(
    val rate: Float,
    val origin: Duration,
    val mark: TimeMark,
  )

  private var run: Run? = null
  private var generation = 0
  private var heldEdge: ShuttleEdge? = null
  private var poll: Job? = null

  val rate: Float? get() = run?.rate

  var isInFlight: Boolean = false
    private set

  var shown: Duration = Duration.ZERO
    private set

  fun begin(
    rate: Float,
    origin: Duration,
  ) {
    if (run == null) shown = landingOf(origin)
    rebase(rate, shown)
  }

  fun moveTo(origin: Duration) {
    val rate = run?.rate ?: return
    rebase(rate, origin)
  }

  fun end() {
    if (run == null) return
    run = null
    generation++
    isInFlight = false
    heldEdge = null
    poll?.cancel()
    poll = null
  }

  fun kick() {
    step()
  }

  private fun rebase(
    rate: Float,
    origin: Duration,
  ) {
    run = Run(rate, origin, timeSource.markNow())
    heldEdge = null
    step()
  }

  private fun step() {
    val run = run ?: return
    if (isInFlight) return
    poll?.cancel()
    poll = null

    val bounds = bounds()
    if (bounds == null || !canPresent()) {
      waitAndStep()
      return
    }

    val playhead = shuttlePlayheadAt(run.origin, run.rate, run.mark.elapsedNow(), bounds)
    if (playhead.edge != null && playhead.edge == heldEdge) return

    val landing = landingOf(playhead.position)
    if (landing == shown) {
      holdEdge(playhead.edge, landing)
      if (playhead.edge == null) waitAndStep()
      return
    }

    isInFlight = true
    val issuedIn = generation
    present(playhead.position) { landed ->
      if (issuedIn != generation) {
        if (this.run == null) onLateFrame(landed)
        return@present
      }
      isInFlight = false
      shown = landed
      onFrame(landed)
      holdEdge(playhead.edge, landed)
      step()
    }
  }

  private fun holdEdge(
    edge: ShuttleEdge?,
    position: Duration,
  ) {
    if (edge == heldEdge) return
    heldEdge = edge
    if (edge != null) onEdge(edge, position)
  }

  private fun waitAndStep() {
    poll =
      scope.launch {
        delay(pollInterval)
        poll = null
        step()
      }
  }
}
