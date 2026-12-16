package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.FrameWriter
import androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER
import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.Volatile

internal class RouteSeekGate(
  private val hold: SeekHold,
  private val onPlayback: (Runnable) -> Unit,
  private val onKeptBack: () -> Unit = {},
  private val post: (Runnable) -> Unit,
) {
  private var serial = 0

  @Volatile
  private var handed = 0

  @Volatile
  private var wanted = 0

  private var waiting = false

  private var pendingSerial = 0

  private var pendingMs: Long? = null

  private val pendingReferences = ArrayDeque<Long>()

  @Volatile
  private var reference = NO_REFERENCE

  private var player: Player? = null

  private val afterHand = mutableListOf<() -> Unit>()

  private var lastStream = Int.MIN_VALUE

  private var showing = 0

  private var hiding = false

  private val inFlight = ArrayDeque<InFlightFrame>()

  private var shownStream: Int? = null

  private val keptBack = AtomicBoolean()

  fun queued(displayTimeNs: Long) {
    synchronized(inFlight) { inFlight.addLast(InFlightFrame(displayTimeNs, showing, hiding)) }
  }

  fun refused(count: Int) {
    synchronized(inFlight) { repeat(minOf(count, inFlight.size)) { inFlight.removeLast() } }
  }

  fun streamOf(displayTimeNs: Long): Int? =
    synchronized(inFlight) {
      val at = inFlight.indexOfLast { it.displayTimeNs == displayTimeNs }
      if (at < 0) return null
      repeat(at) { inFlight.removeFirst() }
      inFlight.first().stream.also { shownStream = it }
    }

  fun opensStream(displayTimeNs: Long): Boolean =
    synchronized(inFlight) {
      val stream = inFlight.lastOrNull { it.displayTimeNs == displayTimeNs }?.stream
      stream == null || stream != shownStream
    }

  fun hides(displayTimeNs: Long): Boolean =
    synchronized(inFlight) { inFlight.lastOrNull { it.displayTimeNs == displayTimeNs }?.hidden == true }

  fun keepsBack(
    displayTimeNs: Long,
    waits: Boolean,
  ): Boolean {
    val hidden = hides(displayTimeNs)
    val waiting = !hidden && waits && !opensStream(displayTimeNs)
    keptBack.set(waiting)
    if (waiting) onKeptBack()
    return hidden || waiting
  }

  fun takeKeptBack(): Boolean = keptBack.getAndSet(false)

  fun wants(stream: Int?): Boolean = stream == wanted

  fun seekTo(
    player: Player,
    positionMs: Long,
    referencesMs: List<Long> = emptyList(),
    onWanted: () -> Unit = {},
    then: () -> Unit = {},
  ) {
    this.player = player
    keptBack.set(false)
    val asked = ++serial
    val skipped = !waiting && referencesMs.isEmpty() && player.skipsSeekTo(positionMs)
    wanted = if (skipped) handed else asked
    reference = NO_REFERENCE
    pendingReferences.clear()
    onWanted()
    if (waiting || referencesMs.isNotEmpty()) {
      pendingSerial = asked
      pendingMs = positionMs
      pendingReferences += referencesMs
      afterHand += then
      if (!waiting) handPending(player)
      return
    }
    if (!skipped) hand(player, asked, positionMs)
    then()
  }

  fun openThrough(
    player: Player,
    referencesMs: List<Long>,
    positionMs: Long,
    then: () -> Unit,
  ) {
    reset()
    this.player = player
    reference = handed
    waiting = true
    pendingSerial = ++serial
    wanted = pendingSerial
    pendingMs = positionMs
    pendingReferences += referencesMs.drop(1)
    afterHand += then
  }

  fun admits(discontinuity: Int): Boolean {
    if (discontinuity != C.INDEX_UNSET && discontinuity > lastStream) {
      lastStream = discontinuity
      val started = handed
      showing = started
      post { streamStarted(started) }
    }
    hiding = showing == reference
    return hiding || showing == wanted
  }

  fun reset() {
    waiting = false
    pendingMs = null
    pendingReferences.clear()
    reference = NO_REFERENCE
    afterHand.clear()
    wanted = handed
    keptBack.set(false)
    synchronized(inFlight) { shownStream = null }
  }

  private fun streamStarted(started: Int) {
    if (!waiting || started != handed) return
    waiting = false
    handPending(player ?: return)
  }

  private fun handPending(standing: Player) {
    val targetMs = pendingMs ?: return
    val positionMs = pendingReferences.firstOrNull() ?: targetMs
    if (standing.skipsSeekTo(positionMs)) {
      hand(standing, ++serial, seekNudgeMs(positionMs))
      return
    }
    if (pendingReferences.removeFirstOrNull() != null) {
      reference = ++serial
      hand(standing, reference, positionMs)
      return
    }
    pendingMs = null
    hand(standing, pendingSerial, positionMs)
    val then = afterHand.toList()
    afterHand.clear()
    then.forEach { it() }
  }

  private fun hand(
    player: Player,
    asked: Int,
    positionMs: Long,
  ) {
    handed = asked
    waiting = true
    hold.hold()
    try {
      player.seekTo(positionMs)
    } finally {
      onPlayback { hold.release() }
    }
  }
}

private class InFlightFrame(
  val displayTimeNs: Long,
  val stream: Int,
  val hidden: Boolean,
)

private const val NO_REFERENCE = -1

internal fun behindMedia3Release(
  onPlayback: (Runnable) -> Unit,
  onApplication: (Runnable) -> Unit,
): (Runnable) -> Unit = { task -> onPlayback { onApplication(task) } }

@ExperimentalApi
internal class GatedFrameProcessor(
  private val processor: FrameProcessor,
  private val gate: RouteSeekGate,
  private val listenerExecutor: Executor,
  private val listener: FrameProcessor.Listener,
  private val output: FrameWriter,
  private val drawsToSurface: () -> Boolean,
  private val onStream: (Int) -> Unit = {},
) : FrameProcessor by processor {
  private var queuedStream = C.INDEX_UNSET

  override fun signalEndOfStream() {
    if (drawsToSurface()) processor.signalEndOfStream() else output.signalEndOfStream()
  }

  override fun queue(frames: List<AsyncFrame>): Boolean {
    val discontinuity =
      (
        frames
          .firstOrNull()
          ?.frame
          ?.metadata
          ?.get(KEY_FRAME_DISCONTINUITY_NUMBER) as? Number
      )?.toInt()
        ?: C.INDEX_UNSET
    val admitted = gate.admits(discontinuity)
    if (admitted && drawsToSurface()) {
      if (discontinuity != C.INDEX_UNSET && discontinuity > queuedStream) {
        queuedStream = discontinuity
        onStream(discontinuity)
      }
      frames.forEach { gate.queued(it.frame.displayTimeNs) }
      val accepted = processor.queue(frames)
      if (!accepted) gate.refused(frames.size)
      return accepted
    }
    frames.forEach { dropped ->
      listenerExecutor.execute { listener.onFrameProcessed(dropped.frame, dropped.acquireFence) }
    }
    return true
  }
}

internal val Frame.displayTimeNs: Long
  @ExperimentalApi get() = (metadata[Frame.KEY_DISPLAY_TIME_NS] as? Number)?.toLong() ?: C.TIME_UNSET
